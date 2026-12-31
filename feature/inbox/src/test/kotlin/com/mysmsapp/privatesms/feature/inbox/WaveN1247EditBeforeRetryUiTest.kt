package com.mysmsapp.privatesms.feature.inbox

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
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
class WaveN1247EditBeforeRetryUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun failedSmsFooter_showsAccessibleEditButton_with48dpTouchTarget() {
        var editClicks = 0
        val meta =
            OutboundMessageMeta(
                providerUri = "content://sms/42",
                status = OutboundMessageStatus.FAILED,
                simLabel = "SIM 1",
                subscriptionId = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                OutboundFailedFooter(
                    messageId = "sms:42",
                    meta = meta,
                    mmsMeta = null,
                    onRetryClick = {},
                    onEditClick = { editClicks += 1 },
                    onDeleteClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("edit_failed_sms_sms:42")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, editClicks)
    }

    @Test
    fun failedMmsFooter_hidesEditButton() {
        val meta =
            OutboundMessageMeta(
                providerUri = "content://mms/99",
                status = OutboundMessageStatus.FAILED,
                simLabel = "SIM 1",
                subscriptionId = 1,
            )
        val mmsMeta =
            MmsMessageMeta(
                mmsId = 99L,
                parts = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                OutboundFailedFooter(
                    messageId = "mms:99",
                    meta = meta,
                    mmsMeta = mmsMeta,
                    onRetryClick = {},
                    onEditClick = {},
                    onDeleteClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_failed_sms_mms:99").assertDoesNotExist()
        composeRule.onNodeWithTag("retry_sms_mms:99").assertIsDisplayed()
    }

    @Test
    fun conversationScreen_rendersEditButton_editingBanner_andDisablesSendWhenBlank() {
        var cancelClicks = 0
        var startEditClicks = 0
        val uiState =
            buildEditFailedScreenUiState(
                onStartEdit = { startEditClicks += 1 },
                onCancelEdit = { cancelClicks += 1 },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = uiState,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        if (System.getenv("CAPTURE_EDIT_FAILED_SMS_SCREENSHOT") == "true" ||
            System.getProperty("captureEditFailedSmsScreenshot") == "true"
        ) {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File("/tmp/wave_n1247_edit_failed_sms.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }

        composeRule.onNodeWithTag("edit_failed_sms_sms:42").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_edit_failed_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Editing failed message").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_send_button").assertIsNotEnabled()
        composeRule
            .onNodeWithTag("conversation_edit_failed_dismiss_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, startEditClicks)
        assertEquals(1, cancelClicks)
    }

    private fun buildEditFailedScreenUiState(
        onStartEdit: () -> Unit,
        onCancelEdit: () -> Unit,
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
            replyDraft = "   ",
            editingFailedMessage =
                EditingFailedMessageTarget(
                    messageId = "sms:42",
                    providerUri = "content://sms/42",
                    originalBody = "Typo message to fix",
                ),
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
                    onStartEditFailedMessage = { onStartEdit() },
                    onCancelEditFailedMessage = onCancelEdit,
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
                    body = "Typo message to fix",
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
