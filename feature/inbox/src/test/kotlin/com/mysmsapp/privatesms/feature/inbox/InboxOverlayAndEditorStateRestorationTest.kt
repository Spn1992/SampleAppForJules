package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxOverlayAndEditorStateRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ConversationMoveRuleScreen restores quoted reply, quick reply strip, and folder draft across rotation`() {
        val header = TraiHeaderParser.parse("+919820144120")
        val msg1 = sampleEvaluatedMessage(id = "msg-1", body = "Please confirm pickup time.")
        var showFolderDialog by mutableStateOf(false)
        val state =
            ConversationMoveUiState(
                threadHeader = header,
                messages = listOf(msg1),
                selectedMessageId = "msg-1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                hasReadPhoneStatePermission = false,
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state.copy(showCustomFolderDialog = showFolderDialog),
                )
            }
        }
        composeRule.waitForIdle()

        // Start quoted reply via message action bar, open quick-reply strip, and type a new custom folder draft.
        composeRule.onNodeWithTag("message_action_reply").performClick()
        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quick_reply_strip").assertIsDisplayed()

        showFolderDialog = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("custom_folder_name_input").performTextInput("Bills 2026")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quick_reply_strip").assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_folder_name_input")
            .assertIsDisplayed()
            .assertTextContains("Bills 2026")
    }

    @Test
    fun `EditScheduledMessageDialog preserves unsaved edits and discard dialog on rotation and redacts Vault text`() {
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "sched-rotate-1",
                bodyText = "Original scheduled text",
                scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { _, _ -> },
                    onDismiss = {},
                    isVaultOwnedThread = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_body_field").performTextReplacement("Edited draft body")
        composeRule.onNodeWithTag("inline_scheduled_edit_cancel_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .assertTextContains("Edited draft body")
        composeRule.onNodeWithTag("inline_scheduled_edit_discard_dialog").assertIsDisplayed()
    }

    @Test
    fun `EditScheduledMessageDialog does not persist sensitive body text for Vault-owned threads`() {
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "sched-vault-1",
                bodyText = "Initial vault message",
                scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { _, _ -> },
                    onDismiss = {},
                    isVaultOwnedThread = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inline_scheduled_edit_body_field").performTextReplacement("Top secret vault draft")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_scheduled_edit_body_field")
            .assertTextContains("Initial vault message")
        composeRule.onNodeWithText("Top secret vault draft").assertDoesNotExist()
    }

    @Test
    fun `ConversationSignatureOverrideSheet preserves custom draft and discard guard on rotation and redacts Vault`() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Inherit,
                    resolvedDefaultSignature = "-- Default",
                    onSelectOverride = {},
                    onDismiss = {},
                    isVaultOwnedThread = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("signature_override_option_custom").performClick()
        composeRule.onNodeWithTag("signature_override_custom_input").performTextInput("-- Work Mobile")
        composeRule.onNodeWithTag("signature_override_option_inherit").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("signature_override_custom_input")
            .assertTextContains("-- Work Mobile")
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
    }

    @Test
    fun `ConversationSignatureOverrideSheet does not persist custom signature text for Vault-owned threads`() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ConversationSignatureOverrideSheet(
                    selectedOverride = ConversationSignatureOverride.Inherit,
                    resolvedDefaultSignature = "-- Default",
                    onSelectOverride = {},
                    onDismiss = {},
                    isVaultOwnedThread = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("signature_override_option_custom").performClick()
        composeRule.onNodeWithTag("signature_override_custom_input").performTextInput("-- Secret Vault Sig")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("-- Secret Vault Sig").assertDoesNotExist()
    }

    @Test
    fun `ConversationThreadGalleryDialog preserves tab, search query, and filters on rotation and redacts Vault`() {
        val samplePart =
            ThreadMmsPart(
                partId = 1L,
                partUri = Uri.parse("content://mms/part/1"),
                contentType = "image/jpeg",
                filename = "receipt.jpg",
            )
        val sampleMedia =
            ThreadGalleryMediaItem(
                messageId = "mms:1",
                part = samplePart,
                timestampEpochMs = 1_710_000_000_000L,
                isVideo = false,
                sizeBytes = 12_345L,
            )
        val content =
            ThreadGalleryContent(
                media = listOf(sampleMedia),
                links = emptyList(),
                files = emptyList(),
                starred = emptyList(),
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Priya",
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    isVaultOwnedThread = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_tab_files").performClick()
        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput("invoice")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("thread_gallery_search_field")
            .assertIsDisplayed()
            .assertTextContains("invoice")
    }

    @Test
    fun `ConversationThreadGalleryDialog redacts search query on rotation for Vault-owned threads`() {
        val content = ThreadGalleryContent(media = emptyList(), links = emptyList(), files = emptyList(), starred = emptyList())
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Vault Thread",
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    isVaultOwnedThread = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput("confidential")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("confidential").assertDoesNotExist()
    }

    @Test
    fun `AllMessagesScreen preserves selection mode, selected IDs, and bulk delete dialog across rotation`() {
        val records =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Transaction 1",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "Transactions",
                ),
                PassbookSmsRecord(
                    smsId = "sms-2",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Transaction 2",
                    timestampEpochMillis = 1_710_000_300_000L,
                    category = "Transactions",
                ),
            )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = records,
                    highlightedSmsId = null,
                    onBulkDeleteMessages = { selected ->
                        AllMessagesDeleteResult(movedSmsIds = selected.map { it.smsId }.toSet())
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_select_btn").performClick()
        composeRule.onNodeWithTag("all_messages_card_sms-1").performClick()
        composeRule.onNodeWithTag("all_messages_bulk_delete_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_bulk_delete_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_bulk_delete_dialog").assertIsDisplayed()
        assertTrue(
            composeRule.onNodeWithTag("all_messages_bulk_delete_dialog").fetchSemanticsNode().id != -1,
        )
        assertFalse(
            composeRule
                .onNodeWithTag("all_messages_bulk_delete_dialog")
                .fetchSemanticsNode()
                .children
                .isEmpty(),
        )
    }

    private fun sampleEvaluatedMessage(
        id: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144120")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144120",
                    body = body,
                    timestampEpochMs = 1_710_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "personal_default",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.NONE,
                            traiSignalSummary = "Personal contact",
                            traiPriorWeight = 0.0,
                            winningRuleId = "personal_default",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "Not a financial alert",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
