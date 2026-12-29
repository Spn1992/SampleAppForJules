package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN1070ChatExportSnapshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `save to device reuses one snapshot across preview, two date changes, validation, and export`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("chat_export_n1070_save", ".txt", context.cacheDir).apply { deleteOnExit() }
        val launchedRequests = mutableListOf<CreateExportDocumentRequest>()
        val registryOwner = createFakeExportRegistryOwner(launchedRequests) { Uri.fromFile(tempFile) }
        val nowMs = System.currentTimeMillis()
        val fullHistory =
            listOf(
                ExportableChatMessage("m1", nowMs - TimeUnit.DAYS.toMillis(2), "INBOUND", "Alex", "PERSONAL", "Two days ago"),
                ExportableChatMessage("m2", nowMs - TimeUnit.DAYS.toMillis(45), "INBOUND", "Alex", "PERSONAL", "Forty-five days ago"),
                ExportableChatMessage("m3", nowMs - TimeUnit.DAYS.toMillis(200), "INBOUND", "Alex", "PERSONAL", "Two hundred days ago"),
            )
        val loadCount = AtomicInteger(0)
        val state = createScreenState(nowMs) { fullHistory.also { loadCount.incrementAndGet() } }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()
        openExportDialog()

        selectDateRangeChip("last_30_days", expectedPreview = "1 message matches")
        assertEquals(1, loadCount.get())
        selectDateRangeChip("last_90_days", expectedPreview = "2 messages match")
        assertEquals(1, loadCount.get())
        selectDateRangeChip("last_year", expectedPreview = "3 messages match")
        assertEquals(1, loadCount.get())

        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { launchedRequests.size == 1 && tempFile.length() > 0L }
        composeRule.waitForIdle()

        assertEquals("Full history must load exactly once for SAVE_TO_DEVICE", 1, loadCount.get())
        val exportedText = tempFile.readText()
        assertTrue(exportedText.contains("Two days ago"))
        assertTrue(exportedText.contains("Forty-five days ago"))
        assertTrue(exportedText.contains("Two hundred days ago"))
    }

    @Test
    fun `share export reuses one snapshot loaded during preview counting`() {
        val nowMs = System.currentTimeMillis()
        val fullHistory =
            listOf(
                ExportableChatMessage("m1", nowMs - TimeUnit.DAYS.toMillis(2), "INBOUND", "Alex", "PERSONAL", "Recent share msg"),
                ExportableChatMessage("m2", nowMs - TimeUnit.DAYS.toMillis(45), "INBOUND", "Alex", "PERSONAL", "Older share msg"),
            )
        val loadCount = AtomicInteger(0)
        val state = createScreenState(nowMs) { fullHistory.also { loadCount.incrementAndGet() } }

        composeRule.setContent { MySmsTheme { ConversationMoveRuleScreen(state = state) } }
        composeRule.waitForIdle()
        openExportDialog()

        selectDateRangeChip("last_30_days", expectedPreview = "1 message matches")
        assertEquals(1, loadCount.get())

        composeRule.onNodeWithTag("export_delivery_share").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals("Full history must load exactly once for SHARE", 1, loadCount.get())
    }

    @Test
    fun `snapshot invalidates on dialog dismiss, state messages change, and cancelled document picker`() {
        val nowMs = System.currentTimeMillis()
        val launchedRequests = mutableListOf<CreateExportDocumentRequest>()
        val cancelRegistryOwner = createFakeExportRegistryOwner(launchedRequests) { null }
        val loadCount = AtomicInteger(0)
        val initialHistory =
            listOf(ExportableChatMessage("m1", nowMs - TimeUnit.DAYS.toMillis(2), "INBOUND", "Alex", "PERSONAL", "First msg"))
        var screenState by mutableStateOf(
            createScreenState(nowMs) {
                val attempt = loadCount.incrementAndGet()
                if (attempt >= 3) {
                    initialHistory +
                        ExportableChatMessage("m2", nowMs - TimeUnit.DAYS.toMillis(1), "INBOUND", "Alex", "PERSONAL", "Fresh msg")
                } else {
                    initialHistory
                }
            },
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides cancelRegistryOwner) {
                MySmsTheme { ConversationMoveRuleScreen(state = screenState) }
            }
        }
        composeRule.waitForIdle()
        openExportDialog()
        selectDateRangeChip("last_30_days", expectedPreview = "1 message matches")
        assertEquals(1, loadCount.get())

        composeRule.onNodeWithTag("export_format_cancel_button").performClick()
        composeRule.waitForIdle()
        openExportDialog()
        composeRule.waitUntil(timeoutMillis = 3_000L) { loadCount.get() == 2 }

        composeRule.runOnIdle {
            screenState =
                screenState.copy(
                    messages = screenState.messages + sampleMessage(screenState.threadHeader, "loaded-2", "New arrival", nowMs),
                )
        }
        composeRule.waitForIdle()
        assertEquals("Changing state.messages must invalidate snapshot and reload", 3, loadCount.get())
        composeRule.onNodeWithTag("export_match_count_preview").assertTextContains("2 messages match")

        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { launchedRequests.size == 1 }
        composeRule.waitForIdle()

        openExportDialog()
        composeRule.waitUntil(timeoutMillis = 3_000L) { loadCount.get() == 4 }
        assertEquals("Cancelled document picker must clear cached snapshot", 4, loadCount.get())
    }

    private fun openExportDialog() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun selectDateRangeChip(
        chipKey: String,
        expectedPreview: String,
    ) {
        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}$chipKey")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag("export_match_count_preview").assertTextContains(expectedPreview)
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("export_match_count_preview").assertIsDisplayed().assertTextContains(expectedPreview)
    }

    private fun createFakeExportRegistryOwner(
        launchedRequests: MutableList<CreateExportDocumentRequest>,
        uriProvider: () -> Uri?,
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
                            dispatchResult(requestCode, uriProvider())
                        }
                    }
                }
        }

    private fun createScreenState(
        nowMs: Long,
        onLoadFullExportMessages: suspend () -> List<ExportableChatMessage>,
    ): ConversationMoveUiState {
        val header = TraiHeaderParser.parse("+919820144120")
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(sampleMessage(header, "loaded-1", "Recent loaded message", nowMs)),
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

    private fun sampleMessage(
        header: TraiHeaderInfo,
        messageId: String,
        body: String,
        timestampEpochMs: Long,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = messageId,
                    sender = "+919820144120",
                    body = body,
                    timestampEpochMs = timestampEpochMs,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = messageId,
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$messageId",
                    winningRuleId = "rule-$messageId",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-$messageId",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
}
