package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
class WaveN125ChatExportBottomSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ChatExportFormatDialog renders accessible headings, full-history subtitle, and default TXT selection`() {
        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Alex Rivera",
                    messageCount = 48,
                    hasMoreOlderMessages = true,
                    selectedScope = ChatExportScope.FULL_CONVERSATION,
                    onSelectScope = {},
                    allowShare = true,
                    selectedDelivery = ChatExportDelivery.SAVE_TO_DEVICE,
                    onSelectDelivery = {},
                    selectedFormat = ChatExportFormat.TXT,
                    onSelectFormat = {},
                    onConfirmExport = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Choose scope, delivery, and format. OTP codes are automatically redacted.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("export_section_header_scope")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("export_section_header_delivery")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("export_section_header_format")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("export_format_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("export_format_option_txt")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("export_format_confirm_button")
            .assertIsDisplayed()
            .assertTextContains("Save TXT")
    }

    @Test
    fun `ChatExportFormatDialog updates selection and confirm CTA without triggering export until confirmed`() {
        var selectedDelivery by mutableStateOf(ChatExportDelivery.SAVE_TO_DEVICE)
        var selectedFormat by mutableStateOf(ChatExportFormat.TXT)
        var confirmClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Alex Rivera",
                    messageCount = 48,
                    hasMoreOlderMessages = true,
                    selectedScope = ChatExportScope.FULL_CONVERSATION,
                    onSelectScope = {},
                    allowShare = true,
                    selectedDelivery = selectedDelivery,
                    onSelectDelivery = { selectedDelivery = it },
                    selectedFormat = selectedFormat,
                    onSelectFormat = { selectedFormat = it },
                    onConfirmExport = { confirmClicks += 1 },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_option_pdf").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ChatExportFormat.PDF, selectedFormat)
        assertEquals(0, confirmClicks)
        composeRule.onNodeWithTag("export_format_option_pdf").assertIsSelected()
        composeRule.onNodeWithTag("export_format_option_txt").assertIsNotSelected()
        composeRule.onNodeWithTag("export_format_confirm_button").assertTextContains("Save PDF")

        composeRule.onNodeWithTag("export_delivery_share").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ChatExportDelivery.SHARE, selectedDelivery)
        assertEquals(0, confirmClicks)
        composeRule.onNodeWithTag("export_format_confirm_button").assertTextContains("Share PDF")

        composeRule.onNodeWithTag("export_format_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, confirmClicks)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun `ChatExportFormatDialog footer actions reflow without clipping at 320dp and 200 percent scale`() {
        var dismissClicks = 0
        var confirmClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ChatExportFormatDialog(
                        conversationTitle = "Alex Rivera",
                        messageCount = 48,
                        hasMoreOlderMessages = true,
                        selectedScope = ChatExportScope.FULL_CONVERSATION,
                        onSelectScope = {},
                        allowShare = true,
                        selectedDelivery = ChatExportDelivery.SHARE,
                        onSelectDelivery = {},
                        selectedFormat = ChatExportFormat.PDF,
                        onSelectFormat = {},
                        onConfirmExport = { confirmClicks += 1 },
                        onDismiss = { dismissClicks += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dialogBounds = composeRule.onNodeWithTag("chat_export_format_dialog").fetchSemanticsNode().boundsInRoot
        val cancelBounds = composeRule.onNodeWithTag("export_format_cancel_button").fetchSemanticsNode().boundsInRoot
        val confirmBounds = composeRule.onNodeWithTag("export_format_confirm_button").fetchSemanticsNode().boundsInRoot

        assertTrue("Expected Cancel button within dialog bounds", cancelBounds.right <= dialogBounds.right + 1f)
        assertTrue("Expected Confirm button within dialog bounds", confirmBounds.right <= dialogBounds.right + 1f)
        composeRule
            .onNodeWithTag("export_format_cancel_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("export_format_confirm_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Share PDF")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissClicks)
        assertEquals(1, confirmClicks)
    }

    @Test
    @Suppress("LongMethod")
    fun `ConversationMoveRuleScreen device save shows progress feedback and retries with same parameters on failure`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("chat_export_retry_test", ".pdf", context.cacheDir)
        tempFile.deleteOnExit()
        val launchedRequests = mutableListOf<CreateExportDocumentRequest>()
        var loadAttempts = 0
        val firstAttemptGate = CompletableDeferred<Unit>()
        val fakeRegistryOwner = createFakeExportRegistryOwner(tempFile, launchedRequests)
        val state =
            createExportScreenState {
                loadAttempts += 1
                if (loadAttempts == 1) {
                    firstAttemptGate.await()
                    error("Simulated export read failure")
                }
                listOf(
                    ExportableChatMessage(
                        messageId = "full-1",
                        timestampEpochMs = 1_765_000_000_000L,
                        direction = "INBOUND",
                        sender = "+919820144120",
                        category = "PERSONAL",
                        body = "Full history message",
                    ),
                )
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeRegistryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()
        openExportBottomSheet()

        composeRule.onNodeWithTag("export_format_option_pdf").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_export_format_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_confirm_button").assertTextContains("Save PDF")
        assertTrue(launchedRequests.isEmpty())

        composeRule.onNodeWithTag("export_format_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { loadAttempts == 1 }
        composeRule.onNodeWithTag("chat_export_format_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_export_progress_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Saving PDF transcript…").assertIsDisplayed()
        assertEquals(listOf(ChatExportFormat.PDF), launchedRequests.map { it.format })

        firstAttemptGate.complete(Unit)
        waitForNodeWithText("Retry")
        composeRule
            .onNodeWithText("Couldn't export conversation. Please try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_export_progress_banner").assertDoesNotExist()

        composeRule.onNodeWithText("Retry").performClick()
        waitForNodeWithText("Exported 1 message as PDF (OTP codes redacted)")
        assertEquals(2, loadAttempts)
        assertEquals(
            listOf(ChatExportFormat.PDF, ChatExportFormat.PDF),
            launchedRequests.map { it.format },
        )
    }

    @Test
    fun `ConversationMoveRuleScreen share failure shows Retry snackbar and retries with same parameters`() {
        var loadAttempts = 0
        val secondAttemptGate = CompletableDeferred<Unit>()
        val state =
            createExportScreenState {
                loadAttempts += 1
                if (loadAttempts == 1) {
                    error("Simulated transient share failure")
                }
                secondAttemptGate.await()
                emptyList()
            }

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()
        openExportBottomSheet()

        composeRule.onNodeWithTag("export_delivery_share").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_format_confirm_button").assertTextContains("Share TXT")
        composeRule.onNodeWithTag("export_format_confirm_button").performClick()

        waitForNodeWithText("Retry")
        assertEquals(1, loadAttempts)
        composeRule
            .onNodeWithText("Couldn't prepare transcript to share. Please try again.")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { loadAttempts == 2 }
        composeRule.onNodeWithTag("conversation_export_progress_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Preparing TXT transcript to share…").assertIsDisplayed()

        secondAttemptGate.complete(Unit)
        composeRule.waitForIdle()
    }

    private fun openExportBottomSheet() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun waitForNodeWithText(text: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText(text).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    private fun createFakeExportRegistryOwner(
        tempFile: File,
        launchedRequests: MutableList<CreateExportDocumentRequest>,
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        if (input is CreateExportDocumentRequest) {
                            launchedRequests += input
                            dispatchResult(requestCode, Uri.fromFile(tempFile))
                        }
                    }
                }
        }

    private fun createExportScreenState(onLoadFullExportMessages: suspend () -> List<ExportableChatMessage>): ConversationMoveUiState {
        val header = TraiHeaderParser.parse("+919820144120")
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(sampleExportMessage(header)),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            hasMoreOlderMessages = true,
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
                    onLoadFullExportMessages = onLoadFullExportMessages,
                ),
        )
    }

    private fun sampleExportMessage(header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "m1",
                    sender = "+919820144120",
                    body = "Hello there",
                    timestampEpochMs = 1_765_000_000_000L,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = "m1",
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-m1",
                    winningRuleId = "rule-m1",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-m1",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
}
