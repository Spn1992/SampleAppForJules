package com.mysmsapp.privatesms.feature.inbox

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN491ZeroMatchChatExportGuardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ChatExportFormatDialog shows loading state and disables confirm while counting matches`() {
        var dismissClicks = 0
        var confirmClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Alex",
                    messageCount = 10,
                    matchedMessageCount = null,
                    isCountingMatches = true,
                    onSelectFormat = {},
                    onConfirmExport = { confirmClicks += 1 },
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        val loadingNode =
            composeRule
                .onNodeWithTag("export_match_count_loading")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(
            "Counting banner must expose counting text once in merged semantics",
            1,
            loadingNode.config[SemanticsProperties.Text].size,
        )
        assertNull(
            "Counting banner must not duplicate counting text via ContentDescription",
            loadingNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        val loadingDescendants =
            collectDescendants(
                composeRule
                    .onNodeWithTag("export_match_count_loading", useUnmergedTree = true)
                    .fetchSemanticsNode(),
            )
        assertTrue(
            "Counting spinner must not create a nested live region",
            loadingDescendants.none { it.config.getOrNull(SemanticsProperties.LiveRegion) != null },
        )
        assertTrue(
            "Counting spinner must not duplicate ContentDescription",
            loadingDescendants.none { it.config.getOrNull(SemanticsProperties.ContentDescription) != null },
        )
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("export_format_cancel_button").assertIsEnabled().performClick()
        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .assertIsEnabled()

        assertEquals(0, confirmClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun `ChatExportFormatDialog shows zero-match notice and disables Save and Share buttons`() {
        var confirmClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Alex",
                    messageCount = 5,
                    selectedDelivery = ChatExportDelivery.SHARE,
                    matchedMessageCount = 0,
                    isCountingMatches = false,
                    onSelectFormat = {},
                    onConfirmExport = { confirmClicks += 1 },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val zeroMatchNode =
            composeRule
                .onNodeWithTag("export_zero_match_notice")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(
            "Zero-match banner must merge warning text onto the polite live-region node",
            zeroMatchNode.config[SemanticsProperties.Text].isNotEmpty(),
        )
        assertNull(
            "Zero-match warning icon must remain decorative",
            zeroMatchNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("export_format_cancel_button").assertIsEnabled()
        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}all_messages")
            .performScrollTo()
            .assertIsEnabled()
        assertEquals(0, confirmClicks)
    }

    @Test
    fun `ChatExportFormatDialog shows live match count and enables confirm when matches exist`() {
        var confirmClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Alex",
                    messageCount = 5,
                    matchedMessageCount = 3,
                    isCountingMatches = false,
                    onSelectFormat = {},
                    onConfirmExport = { confirmClicks += 1 },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("export_match_count_preview")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("3 messages match")
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        assertEquals(1, confirmClicks)
    }

    @Test
    fun `PerChatExporter exportToStream aborts with zero bytes on zero-match date range across all formats`() =
        runBlocking {
            val messages =
                listOf(
                    ExportableChatMessage("m1", 1_700_000_000_000L, "INBOUND", "Alex", "PERSONAL", "Old message"),
                )
            val emptyFilter =
                ExportDateRangeFilter.custom(
                    startEpochMs = 1_750_000_000_000L,
                    endEpochMs = 1_760_000_000_000L,
                )

            for (format in ChatExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    PerChatExporter.exportToStream(
                        conversationTitle = "Alex",
                        messages = messages,
                        format = format,
                        outputStream = out,
                        dateRangeFilter = emptyFilter,
                        zoneId = ZoneOffset.UTC,
                    )
                assertEquals("Expected 0 exported messages for $format", 0, result.exportedMessageCount)
                assertTrue("Expected abortedNoMatches=true for $format", result.abortedNoMatches)
                assertEquals("Expected 0 bytes written for $format", 0, out.size())
            }
        }

    @Test
    fun `PerChatExporter exportToUri deletes SAF document and never opens output stream on zero matches`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val authority = "com.mysmsapp.privatesms.test.waven491.saf"
            val providerInfo =
                android.content.pm.ProviderInfo().apply {
                    this.authority = authority
                    this.exported = false
                }
            val registered =
                Robolectric
                    .buildContentProvider(RecordingSafDocumentsProvider::class.java)
                    .create(providerInfo)
                    .get()
            RecordingSafDocumentsProvider.lastInstance = registered
            val docUri = DocumentsContract.buildDocumentUri(authority, "empty-export-doc")
            val messages =
                listOf(
                    ExportableChatMessage("m1", 1_700_000_000_000L, "INBOUND", "Alex", "PERSONAL", "Old message"),
                )
            val emptyFilter =
                ExportDateRangeFilter.custom(
                    startEpochMs = 1_760_000_000_000L,
                    endEpochMs = 1_765_000_000_000L,
                )

            val result =
                PerChatExporter.exportToUri(
                    context = context,
                    uri = docUri,
                    conversationTitle = "Alex",
                    messages = messages,
                    format = ChatExportFormat.TXT,
                    dateRangeFilter = emptyFilter,
                )

            assertEquals(0, result.exportedMessageCount)
            assertTrue(result.abortedNoMatches)
            assertEquals("Output stream must not be opened on zero matches", 0, registered.openFileCalls.get())
            assertTrue("Created SAF document must be deleted on zero matches", registered.deleteDocumentCalled.get())
        }

    @Test
    fun `PerChatExporter shareTranscript aborts without opening share sheet on zero matches`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val messages =
                listOf(
                    ExportableChatMessage("m1", 1_700_000_000_000L, "INBOUND", "Alex", "PERSONAL", "Old message"),
                )
            val emptyFilter =
                ExportDateRangeFilter.custom(
                    startEpochMs = 1_760_000_000_000L,
                    endEpochMs = 1_765_000_000_000L,
                )
            val shareStarted = AtomicBoolean(false)
            val pruneScheduled = AtomicBoolean(false)
            val pruneScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) {
                        pruneScheduled.set(true)
                    }
                }

            val result =
                PerChatExporter.shareTranscript(
                    context = context,
                    conversationTitle = "Alex",
                    messages = messages,
                    format = ChatExportFormat.HTML,
                    dateRangeFilter = emptyFilter,
                    pruneScheduler = pruneScheduler,
                    activityStarter = { shareStarted.set(true) },
                )

            assertEquals(ChatShareResult.NoMatches, result)
            assertFalse("Share sheet must never launch on zero matches", shareStarted.get())
            assertFalse("Orphan prune must not be scheduled when nothing is staged", pruneScheduled.get())
        }

    @Test
    fun `ConversationMoveRuleScreen previews live match count, blocks empty range SAF launch, and exports non-empty range`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("chat_export_n491", ".txt", context.cacheDir).apply { deleteOnExit() }
        val launchedRequests = mutableListOf<CreateExportDocumentRequest>()
        val fakeRegistryOwner = createFakeExportRegistryOwner(tempFile, launchedRequests)
        val header = TraiHeaderParser.parse("+919820144120")
        val state =
            ConversationMoveUiState(
                threadHeader = header,
                messages =
                    listOf(
                        sampleEvaluatedMessage(
                            header = header,
                            messageId = "old-1",
                            body = "Historical message",
                            timestampEpochMs = 1_500_000_000_000L,
                        ),
                    ),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                hasMoreOlderMessages = false,
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeRegistryOwner) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()
        openExportDialog()

        composeRule
            .onNodeWithTag("export_match_count_preview")
            .assertIsDisplayed()
            .assertTextContains("1 message matches")
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_zero_match_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsNotEnabled()
        assertTrue("SAF picker must not be launched on zero matches", launchedRequests.isEmpty())

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}all_messages")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { launchedRequests.size == 1 }
        assertEquals(listOf(ChatExportFormat.TXT), launchedRequests.map { it.format })
    }

    @Test
    fun `ConversationMoveRuleScreen cancels stale async full-history count when scope changes`() {
        val header = TraiHeaderParser.parse("+919820144120")
        val firstLoadStarted = CompletableDeferred<Unit>()
        val firstLoadGate = CompletableDeferred<Unit>()
        val cancelledFirstLoad = AtomicBoolean(false)
        val loadCount = AtomicInteger(0)
        val state =
            createAsyncHistoryState(header) {
                loadCount.incrementAndGet()
                firstLoadStarted.complete(Unit)
                try {
                    firstLoadGate.await()
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    cancelledFirstLoad.set(true)
                    throw cancel
                }
                emptyList()
            }

        composeRule.setContent { MySmsTheme { ConversationMoveRuleScreen(state = state) } }
        composeRule.waitForIdle()
        openExportDialog()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { firstLoadStarted.isCompleted }
        composeRule.onNodeWithTag("export_match_count_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("export_scope_loaded").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_scope_loaded").assertIsSelected()
        composeRule.waitUntil(timeoutMillis = 3_000L) { cancelledFirstLoad.get() }
        composeRule
            .onNodeWithTag("export_match_count_preview")
            .assertIsDisplayed()
            .assertTextContains("1 message matches")
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled()
        assertEquals(1, loadCount.get())
    }

    private fun collectDescendants(node: SemanticsNode): List<SemanticsNode> =
        node.children.flatMap { child -> listOf(child) + collectDescendants(child) }

    private fun openExportDialog() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").performScrollTo().performClick()
        composeRule.waitForIdle()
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

    private fun createAsyncHistoryState(
        header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo,
        onLoadFullExportMessages: suspend () -> List<ExportableChatMessage>,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = header,
            messages =
                listOf(
                    sampleEvaluatedMessage(
                        header = header,
                        messageId = "loaded-1",
                        body = "Recent loaded message",
                        timestampEpochMs = System.currentTimeMillis(),
                    ),
                ),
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

    private fun sampleEvaluatedMessage(
        header: com.mysmsapp.privatesms.core.model.TraiHeaderInfo,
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

    class RecordingSafDocumentsProvider : ContentProvider() {
        val openFileCalls = AtomicInteger(0)
        val deleteDocumentCalled = AtomicBoolean(false)

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "text/plain"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleteDocumentCalled.set(true)
            return 1
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            openFileCalls.incrementAndGet()
            return null
        }

        override fun call(
            method: String,
            arg: String?,
            extras: android.os.Bundle?,
        ): android.os.Bundle? {
            if (method == "android:deleteDocument") {
                deleteDocumentCalled.set(true)
                return android.os.Bundle()
            }
            return super.call(method, arg, extras)
        }

        companion object {
            var lastInstance: RecordingSafDocumentsProvider? = null
        }
    }
}
