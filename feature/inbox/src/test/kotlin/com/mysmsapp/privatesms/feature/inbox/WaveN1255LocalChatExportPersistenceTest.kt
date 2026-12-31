package com.mysmsapp.privatesms.feature.inbox

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN1255LocalChatExportPersistenceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `PendingLocalChatExportStateSaver round-trips primitives and handles corrupt values`() {
        val allowAll = SaverScope { true }
        val original =
            PendingLocalChatExportState(
                format = ChatExportFormat.CSV,
                scope = ChatExportScope.LOADED_ONLY,
                dateRange = ExportDateRangeFilter.custom(startEpochMs = 1_700_000_000_000L, endEpochMs = 1_700_086_400_000L),
            )
        val saved = with(PendingLocalChatExportStateSaver) { allowAll.save(original) }
        assertEquals(original, PendingLocalChatExportStateSaver.restore(saved!!))

        val emptyOriginal = PendingLocalChatExportState()
        val emptySaved = with(PendingLocalChatExportStateSaver) { allowAll.save(emptyOriginal) }
        assertEquals(emptyOriginal, PendingLocalChatExportStateSaver.restore(emptySaved!!))

        val corruptRestored =
            PendingLocalChatExportStateSaver.restore(
                listOf("UNKNOWN_FORMAT", "UNKNOWN_SCOPE", "UNKNOWN_PRESET", "bad-start", null),
            )
        assertNull(corruptRestored?.format)
        assertEquals(ChatExportScope.FULL_CONVERSATION, corruptRestored?.scope)
        assertEquals(ExportDateRangePreset.ALL_MESSAGES, corruptRestored?.dateRange?.preset)
        assertNull(corruptRestored?.dateRange?.startEpochMs)
        assertNull(corruptRestored?.dateRange?.endEpochMs)
    }

    @Test
    fun `chat export preserves pending request across activity recreation and writes output`() {
        val header = TraiHeaderParser.parse("+919820144120")
        val state = createConversationState(header, hasMoreOlderMessages = false)
        val outputFile = File(tempFolder.root, "recreated-chat-export.csv")
        val deferredRegistry = DeferredExportActivityResultRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()
        openExportDialog()

        composeRule.onNodeWithTag("export_format_option_csv").performScrollTo().performClick()
        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { deferredRegistry.lastLaunchedRequestCode != null }
        assertEquals(ChatExportFormat.CSV, deferredRegistry.lastLaunchedInput?.format)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val requestCode = deferredRegistry.lastLaunchedRequestCode!!
        composeRule.runOnUiThread {
            deferredRegistry.dispatchExportUri(requestCode, Uri.fromFile(outputFile))
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) { outputFile.exists() && outputFile.length() > 0L }
        assertTrue(outputFile.readText().contains("Recent loaded message"))
        composeRule.onNodeWithTag("conversation_action_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("CSV", substring = true).assertIsDisplayed()
    }

    @Test
    fun `orphaned SAF document without pending chat export is deleted and shows error banner`() {
        val authority = "com.mysmsapp.privatesms.test.waven1255.inbox.orphan"
        val providerInfo =
            ProviderInfo().apply {
                this.authority = authority
                this.exported = false
            }
        val provider =
            Robolectric
                .buildContentProvider(OrphanSafDocumentsProvider::class.java)
                .create(providerInfo)
                .get()
        val header = TraiHeaderParser.parse("+919820144120")
        val state = createConversationState(header, hasMoreOlderMessages = false)
        val deferredRegistry = DeferredExportActivityResultRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()

        val orphanUri = DocumentsContract.buildDocumentUri(authority, "orphan-export")
        composeRule.runOnUiThread {
            deferredRegistry.dispatchOrphanedResultForContract<CreateChatExportDocumentContract>(orphanUri)
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) { provider.deleteDocumentCalled.get() }
        assertTrue("Orphaned SAF document must be deleted", provider.deleteDocumentCalled.get())
        composeRule.onNodeWithTag("conversation_action_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("interrupted", substring = true).assertIsDisplayed()
    }

    @Test
    fun `full-history pre-validation shows progress banner while loading and clears it before picker`() {
        val header = TraiHeaderParser.parse("+919820144120")
        val loadCalls = AtomicInteger(0)
        val secondLoadStarted = CompletableDeferred<Unit>()
        val secondLoadGate = CompletableDeferred<List<ExportableChatMessage>>()
        val state =
            createConversationState(
                header = header,
                hasMoreOlderMessages = true,
                onLoadFullExportMessages = {
                    val callIndex = loadCalls.incrementAndGet()
                    if (callIndex == 1) {
                        throw IOException("Preview count unavailable")
                    }
                    secondLoadStarted.complete(Unit)
                    secondLoadGate.await()
                },
            )
        val deferredRegistry = DeferredExportActivityResultRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MySmsTheme { ConversationMoveRuleScreen(state = state) }
            }
        }
        composeRule.waitForIdle()
        openExportDialog()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { loadCalls.get() == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_confirm_button").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { secondLoadStarted.isCompleted }

        composeRule
            .onNodeWithTag("conversation_export_progress_banner")
            .assertIsDisplayed()
            .assertTextContains("Loading full conversation history", substring = true)

        secondLoadGate.complete(
            listOf(
                ExportableChatMessage(
                    messageId = "older-1",
                    timestampEpochMs = System.currentTimeMillis(),
                    direction = "INBOUND",
                    sender = "Alex",
                    category = "PERSONAL",
                    body = "Older matching message",
                ),
            ),
        )
        composeRule.waitUntil(timeoutMillis = 3_000L) { deferredRegistry.lastLaunchedRequestCode != null }
        composeRule.onNodeWithTag("conversation_export_progress_banner").assertDoesNotExist()
    }

    private fun openExportDialog() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun createConversationState(
        header: TraiHeaderInfo,
        hasMoreOlderMessages: Boolean,
        onLoadFullExportMessages: (suspend () -> List<ExportableChatMessage>)? = null,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = header,
            messages =
                listOf(
                    sampleMessage(
                        header = header,
                        messageId = "loaded-1",
                        body = "Recent loaded message",
                        timestampEpochMs = System.currentTimeMillis(),
                    ),
                ),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            hasMoreOlderMessages = hasMoreOlderMessages,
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

    private class DeferredExportActivityResultRegistry : ActivityResultRegistry() {
        var lastLaunchedRequestCode: Int? = null
        var lastLaunchedInput: CreateExportDocumentRequest? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (input is CreateExportDocumentRequest) {
                lastLaunchedRequestCode = requestCode
                lastLaunchedInput = input
            }
        }

        inline fun <reified C : ActivityResultContract<*, *>> dispatchOrphanedResultForContract(uri: Uri?) {
            val callbacksField = ActivityResultRegistry::class.java.getDeclaredField("keyToCallback")
            callbacksField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val keyToCallback = callbacksField.get(this) as Map<String, Any>
            val keyToRcField = ActivityResultRegistry::class.java.getDeclaredField("keyToRc")
            keyToRcField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val keyToRc = keyToRcField.get(this) as Map<String, Int>
            val launchedKeysField = ActivityResultRegistry::class.java.getDeclaredField("launchedKeys")
            launchedKeysField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val launchedKeys = launchedKeysField.get(this) as MutableList<String>
            val matchingKey =
                keyToCallback.entries
                    .first { (_, callbackAndContract) ->
                        val contractField = callbackAndContract.javaClass.getDeclaredField("contract")
                        contractField.isAccessible = true
                        contractField.get(callbackAndContract) is C
                    }.key
            if (!launchedKeys.contains(matchingKey)) {
                launchedKeys.add(matchingKey)
            }
            dispatchResult(requireNotNull(keyToRc[matchingKey]), uri)
        }

        fun dispatchExportUri(
            requestCode: Int,
            uri: Uri?,
        ) {
            dispatchResult(requestCode, uri)
        }
    }

    class OrphanSafDocumentsProvider : ContentProvider() {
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
        ): ParcelFileDescriptor? = null

        override fun call(
            method: String,
            arg: String?,
            extras: Bundle?,
        ): Bundle? {
            if (method == "android:deleteDocument") {
                deleteDocumentCalled.set(true)
                return Bundle()
            }
            return super.call(method, arg, extras)
        }
    }
}
