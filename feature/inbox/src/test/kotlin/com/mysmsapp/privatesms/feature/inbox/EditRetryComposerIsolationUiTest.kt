package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class EditRetryComposerIsolationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun outboundFailedActionRow_disablesEditButtonWhenCanRetryIsFalse() {
        var canRetry by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                OutboundFailedActionRow(
                    messageId = "sms:42",
                    canRetry = canRetry,
                    alternateSim = null,
                    onRetryClick = {},
                    onRetryWithSimClick = null,
                    onEditClick = {},
                    onDeleteClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_failed_sms_sms:42").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("retry_sms_sms:42").assertIsNotEnabled()

        canRetry = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_failed_sms_sms:42").assertIsEnabled()
        composeRule.onNodeWithTag("retry_sms_sms:42").assertIsEnabled()
    }

    @Test
    fun editMode_hidesUnrelatedComposerChrome_isolatesSegmentCounter_andRestoresExtrasOnExit() {
        val editedDraft = "Café fixed text"
        val editTarget =
            EditingFailedMessageTarget(
                messageId = "sms:42",
                providerUri = "content://sms/42",
                originalBody = "Original typo",
            )
        var editingState by mutableStateOf<EditingFailedMessageTarget?>(editTarget)

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        buildStateWithStagedExtras(
                            replyDraft = editedDraft,
                            editingFailedMessage = editingState,
                        ),
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        if (System.getenv("CAPTURE_EDIT_ISOLATION_SCREENSHOT") == "true" ||
            System.getProperty("captureEditIsolationScreenshot") == "true"
        ) {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File("/tmp/edit_failed_sms_isolated_composer.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }

        composeRule.onNodeWithTag("conversation_edit_failed_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_signature_preview").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_attachment_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_subject_input").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_attach_button").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_simple_characters_chip").assertDoesNotExist()

        val expectedRawCounter = SmsSegmentCounter.calculate(editedDraft).formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithTag("conversation_segment_counter").assertTextEquals(expectedRawCounter)

        // Exiting edit mode restores staged extras untouched
        editingState = null
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_edit_failed_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_quoted_reply_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_signature_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_attachment_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_subject_input").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_attach_button").assertIsDisplayed()
    }

    private fun buildStateWithStagedExtras(
        replyDraft: String,
        editingFailedMessage: EditingFailedMessageTarget?,
    ): ConversationMoveUiState {
        val header = TraiHeaderParser.parse("+15551112222")
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(buildFailedSmsMessage()),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId =
                mapOf(
                    "sms:42" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/42",
                            status = OutboundMessageStatus.FAILED,
                            simLabel = "SIM 1",
                            subscriptionId = 1,
                        ),
                ),
            replyDraft = replyDraft,
            replySubject = "Staged MMS Subject",
            isSubjectFieldVisible = true,
            globalSignature = "Sent from MySMSApp",
            simpleCharactersEnabled = true,
            activeQuotedReply =
                QuotedReplyTarget(
                    messageId = "sms:10",
                    senderLabel = "Alice",
                    previewText = "Quoted message snippet",
                ),
            pendingAttachments =
                listOf(
                    DraftMmsAttachment(
                        uri = "content://media/photo/1",
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 12_345L,
                    ),
                ),
            editingFailedMessage = editingFailedMessage,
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
                    onStartEditFailedMessage = {},
                    onCancelEditFailedMessage = {},
                ),
        )
    }

    private fun buildFailedSmsMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+15551112222")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "sms:42",
                    sender = "+15551112222",
                    body = "Original typo",
                    timestampEpochMs = 1_766_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = "sms:42",
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-sms-42",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
