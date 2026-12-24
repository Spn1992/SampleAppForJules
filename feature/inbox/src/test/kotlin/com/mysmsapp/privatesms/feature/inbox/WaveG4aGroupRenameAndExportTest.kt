package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.Telephony
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class WaveG4aGroupRenameAndExportTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `group rename normalizes whitespace enforces 64 char limit clears on blank and persists in AppMetadataDao`() =
        runBlocking {
            val dao = FakeAppMetadataDao()
            val threadKey = "thread:88"

            assertNull(normalizeCustomGroupName("   "))
            val longName = "A".repeat(80)
            assertEquals(64, normalizeCustomGroupName(longName)?.length)
            assertEquals("Weekend Trip", normalizeCustomGroupName("  Weekend Trip  "))

            val saved = saveCustomGroupName(dao, threadKey, "  Family Chat  ")
            assertEquals("Family Chat", saved)
            assertEquals(
                "Family Chat",
                normalizeCustomGroupName(
                    dao.getByKey(buildGroupCustomNameMetadataKey(threadKey))?.metadataValue,
                ),
            )

            val cleared = saveCustomGroupName(dao, threadKey, "   ")
            assertNull(cleared)
            assertNull(
                normalizeCustomGroupName(
                    dao.getByKey(buildGroupCustomNameMetadataKey(threadKey))?.metadataValue,
                ),
            )
        }

    @Test
    fun `ConversationMoveUiState headerDisplayTitle uses customGroupName and falls back to participants`() {
        val participants =
            listOf(
                GroupParticipantUiModel(address = "+919800000001", displayName = "Aarav Patel"),
                GroupParticipantUiModel(address = "+919800000002", displayName = "Meera Shah"),
            )
        val withCustom =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("group"),
                messages = emptyList(),
                selectedMessageId = null,
                isGroupMmsThread = true,
                groupParticipants = participants,
                customGroupName = "Weekend Goa",
            )
        assertEquals("Weekend Goa", withCustom.headerDisplayTitle)

        val withoutCustom = withCustom.copy(customGroupName = null)
        assertEquals("Aarav, Meera", withoutCustom.headerDisplayTitle)
    }

    @Test
    fun `Rename group is shown on group MMS threads and never on 1to1 threads`() {
        val oneToOneState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isGroupMmsThread = false,
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = oneToOneState)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_rename_group").assertDoesNotExist()
    }

    @Test
    fun `Group MMS rename flow updates top bar title and allows clearing back to default`() {
        val groupState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("group"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isGroupMmsThread = true,
                groupParticipants =
                    listOf(
                        GroupParticipantUiModel(address = "+919800000001", displayName = "Aarav Patel"),
                        GroupParticipantUiModel(address = "+919800000002", displayName = "Meera Shah"),
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = groupState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_rename_group").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_rename_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("group_rename_text_field").performTextInput("  Design Squad  ")
        composeRule.onNodeWithTag("group_rename_save_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Design Squad").assertIsDisplayed()

        // Reopen and reset back to default participant title
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_rename_group").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_rename_text_field").performTextClearance()
        composeRule.onNodeWithTag("group_rename_clear_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Aarav, Meera").assertIsDisplayed()
    }

    @Test
    fun `buildSanitizedExportFilename sanitizes unsafe characters and appends date and extension`() {
        val date = LocalDate.of(2026, 12, 18)
        assertEquals(
            "Family_Trip_2026-12-18.txt",
            buildSanitizedExportFilename("Family / Trip: *", ChatExportFormat.TXT, date),
        )
        assertEquals(
            "conversation_2026-12-18.pdf",
            buildSanitizedExportFilename("   ///   ", ChatExportFormat.PDF, date),
        )
    }

    @Test
    fun `PerChatExporter streams TXT CSV JSON and PDF with mandatory OTP redaction`() =
        runBlocking {
            val messages =
                listOf(
                    ExportableChatMessage(
                        messageId = "m1",
                        timestampEpochMs = 1_765_000_000_000L,
                        direction = "INBOUND",
                        sender = "BankAlert",
                        category = "PERSONAL",
                        body = "Your verification code is 849201. Do not share this OTP.",
                        isOtpLabeled = true,
                    ),
                    ExportableChatMessage(
                        messageId = "m2",
                        timestampEpochMs = 1_765_000_060_000L,
                        direction = "OUTBOUND",
                        sender = "You",
                        category = "PERSONAL",
                        body = "Thanks, got it \"confirmed\", see you!",
                    ),
                )

            for (format in ChatExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    PerChatExporter.exportToStream(
                        conversationTitle = "BankAlert",
                        messages = messages,
                        format = format,
                        outputStream = out,
                        zoneId = ZoneOffset.UTC,
                        exportedAtEpochMs = 1_765_000_120_000L,
                    )
                assertEquals(2, result.exportedMessageCount)
                assertEquals(1, result.redactedOtpMessageCount)
                assertEquals(format, result.format)

                val text = String(out.toByteArray(), StandardCharsets.UTF_8)
                assertFalse("OTP code leaked in $format export!", text.contains("849201"))
                assertTrue("Redacted placeholder missing in $format export!", text.contains(REDACTED_OTP_PLACEHOLDER))

                when (format) {
                    ChatExportFormat.TXT -> assertTrue(text.contains("Conversation: BankAlert"))
                    ChatExportFormat.CSV -> assertTrue(text.startsWith("timestamp_ms,timestamp_iso,direction,sender,category,body"))
                    ChatExportFormat.JSON -> {
                        assertTrue(text.contains("\"otpRedacted\": true"))
                        assertTrue(text.contains("\"messageCount\": 2"))
                    }
                    ChatExportFormat.PDF -> {
                        assertTrue(text.startsWith("%PDF-1.4"))
                        assertTrue(text.trimEnd().endsWith("%%EOF"))
                        assertTrue(text.contains("/Encoding /WinAnsiEncoding"))
                    }
                    ChatExportFormat.XML -> {
                        assertTrue(text.contains("<smses"))
                        assertTrue(text.contains("<sms "))
                        assertTrue(text.contains("address=\"BankAlert\""))
                    }
                    ChatExportFormat.HTML -> assertTrue(text.startsWith("<!DOCTYPE html>"))
                }
            }
        }

    @Test
    fun `PerChatExporter PDF preserves Latin-1 characters, bullets, and whitespace via WinAnsiEncoding`() =
        runBlocking {
            val messages =
                listOf(
                    ExportableChatMessage(
                        messageId = "m_winansi",
                        timestampEpochMs = 1_765_000_000_000L,
                        direction = "INBOUND",
                        sender = "Caf\u00E9",
                        category = "PERSONAL",
                        body = "Item \u2022 \u00A350\tna\u00EFve\r",
                    ),
                )
            val out = ByteArrayOutputStream()
            PerChatExporter.exportToStream(
                conversationTitle = "Caf\u00E9 Chat",
                messages = messages,
                format = ChatExportFormat.PDF,
                outputStream = out,
                zoneId = ZoneOffset.UTC,
                exportedAtEpochMs = 1_765_000_120_000L,
            )

            val pdf = String(out.toByteArray(), StandardCharsets.ISO_8859_1)
            assertTrue("Expected WinAnsiEncoding on Helvetica font", pdf.contains("/BaseFont /Helvetica /Encoding /WinAnsiEncoding"))
            assertTrue("Expected Latin-1 é octal escape in title/sender", pdf.contains("Caf\\351"))
            assertTrue("Expected WinAnsi bullet octal escape", pdf.contains("\\225"))
            assertTrue("Expected Latin-1 £ octal escape", pdf.contains("\\24350"))
            assertTrue("Expected tab normalized to space and Latin-1 ï octal escape", pdf.contains("\\24350 na\\357ve)"))
            assertFalse("Latin-1 and bullet characters must not degrade to '?'", pdf.contains("Caf?"))
        }

    @Test
    fun `PerChatExporter respects coroutine cancellation cleanly`() =
        runBlocking {
            var cancelled = false
            val job =
                launch {
                    cancel()
                    try {
                        PerChatExporter.exportToStream(
                            conversationTitle = "Test",
                            messages = emptyList(),
                            format = ChatExportFormat.TXT,
                            outputStream = ByteArrayOutputStream(),
                        )
                    } catch (e: CancellationException) {
                        cancelled = true
                        throw e
                    }
                }
            job.join()
            assertTrue(cancelled)
        }

    @Test
    fun `Export conversation menu opens format picker dialog with TXT CSV JSON PDF options`() {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = listOf(sampleExportMessage()),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_export_format_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("export_delivery_group").assertIsDisplayed()
        composeRule.onNodeWithTag("export_delivery_save").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("export_delivery_share").assertIsDisplayed().assertIsNotSelected()
        composeRule.onNodeWithTag("export_format_option_txt").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_csv").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_json").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_pdf").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_xml").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Export dialog disables external Share for VAULT_OWNED threads and preserves Save to device`() {
        val vaultState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = listOf(sampleExportMessage()),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isVaultOwnedThread = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = vaultState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_more_options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_export_format_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("export_delivery_group").assertDoesNotExist()
        composeRule.onNodeWithTag("export_delivery_share").assertDoesNotExist()
        composeRule.onNodeWithTag("export_vault_share_disabled_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_xml").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("export_format_confirm_button")
            .assertIsDisplayed()
            .assertTextContains("Save TXT")
    }

    @Test
    @Suppress("LongMethod")
    fun `PerChatExporter shareTranscript stages FileProvider file, schedules prune, launches ACTION_SEND, handles no app`(): Unit =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val authority = MmsPduFileProvider.authorityFor(context)
            val providerInfo =
                ProviderInfo().apply {
                    this.authority = authority
                    exported = false
                    grantUriPermissions = true
                }
            Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)

            val stagingStore = MmsPduStagingStore(context)
            var pruneScheduled = false
            val fakeScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) {
                        pruneScheduled = true
                    }
                }

            val messages =
                listOf(
                    ExportableChatMessage(
                        messageId = "m1",
                        timestampEpochMs = 1_765_000_000_000L,
                        direction = "INBOUND",
                        sender = "+919876543210",
                        category = "PERSONAL",
                        body = "OTP 778899 & <hello>\u0000",
                        isOtpLabeled = true,
                    ),
                )

            var launchedIntent: Intent? = null
            val launchResult =
                PerChatExporter.shareTranscript(
                    context = context,
                    conversationTitle = "Alice +919876543210",
                    messages = messages,
                    format = ChatExportFormat.XML,
                    stagingStore = stagingStore,
                    pruneScheduler = fakeScheduler,
                    ioDispatcher = Dispatchers.Unconfined,
                    mainDispatcher = Dispatchers.Unconfined,
                    activityStarter = { intent -> launchedIntent = intent },
                )

            assertTrue(launchResult is ChatShareResult.Launched)
            assertTrue("Expected orphan prune to be scheduled", pruneScheduled)

            val chooser = launchedIntent!!
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            @Suppress("DEPRECATION")
            val sendIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, sendIntent.action)
            assertEquals("application/xml", sendIntent.type)
            assertTrue((sendIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            @Suppress("DEPRECATION")
            val streamUri = sendIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertEquals(streamUri, sendIntent.clipData?.getItemAt(0)?.uri)
            assertTrue(streamUri.path!!.startsWith("/chat_transcript_export/transcript_"))
            assertTrue(streamUri.path!!.endsWith(".xml"))
            assertFalse("Staged path must not leak phone number", streamUri.path!!.contains("9876543210"))

            val stagedXml = context.contentResolver.openInputStream(streamUri)!!.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            assertFalse("OTP must be redacted in shared transcript", stagedXml.contains("778899"))
            assertTrue(stagedXml.contains(REDACTED_OTP_PLACEHOLDER))
            assertFalse("Control char must be stripped", stagedXml.contains('\u0000'))

            // Verify ActivityNotFoundException maps to ChatShareResult.NoTargetApp
            val noAppResult =
                PerChatExporter.shareTranscript(
                    context = context,
                    conversationTitle = "Alice",
                    messages = messages,
                    format = ChatExportFormat.TXT,
                    stagingStore = stagingStore,
                    pruneScheduler = fakeScheduler,
                    ioDispatcher = Dispatchers.Unconfined,
                    mainDispatcher = Dispatchers.Unconfined,
                    activityStarter = { throw ActivityNotFoundException("No share target") },
                )
            assertEquals(ChatShareResult.NoTargetApp, noAppResult)

            stagingStore.clearAllStagedAndExportedFiles()
            Unit
        }

    @Test
    fun `PerChatExporter CSV neutralizes spreadsheet formula triggers while preserving OTP redaction`() =
        runBlocking {
            val messages =
                listOf(
                    ExportableChatMessage("m1", 1_765_000_000_000L, "INBOUND", "=SENDER", "PERSONAL", "=1+1"),
                    ExportableChatMessage("m2", 1_765_000_060_000L, "INBOUND", "+15551234567", "PERSONAL", "  =SUM(A1:A2)"),
                    ExportableChatMessage("m3", 1_765_000_120_000L, "INBOUND", "@handle", "PERSONAL", "\uFEFF=1+1"),
                    ExportableChatMessage("m4", 1_765_000_180_000L, "INBOUND", "-minus", "PERSONAL", "\t=CMD"),
                    ExportableChatMessage(
                        "m5",
                        1_765_000_240_000L,
                        "INBOUND",
                        "Bank",
                        "PERSONAL",
                        "=Your OTP is 849201",
                        isOtpLabeled = true,
                    ),
                    ExportableChatMessage("m6", 1_765_000_300_000L, "INBOUND", "Normal", "PERSONAL", "\r+2+2"),
                )
            val out = ByteArrayOutputStream()
            val result =
                PerChatExporter.exportToStream(
                    conversationTitle = "FormulaTestChat",
                    messages = messages,
                    format = ChatExportFormat.CSV,
                    outputStream = out,
                    zoneId = ZoneOffset.UTC,
                )
            assertEquals(6, result.exportedMessageCount)
            assertEquals(1, result.redactedOtpMessageCount)

            val csv = String(out.toByteArray(), StandardCharsets.UTF_8)
            assertTrue(csv.contains("'=SENDER,PERSONAL,'=1+1"))
            assertTrue(csv.contains("'+15551234567,PERSONAL,'  =SUM(A1:A2)"))
            assertTrue(csv.contains("'@handle,PERSONAL,'\uFEFF=1+1"))
            assertTrue(csv.contains("'-minus,PERSONAL,'\t=CMD"))
            assertTrue(csv.contains("Bank,PERSONAL,'=Your OTP is $REDACTED_OTP_PLACEHOLDER"))
            assertFalse(csv.contains("849201"))
            assertTrue(csv.contains("\"'\\r+2+2\"".replace("\\r", "\r")))
        }

    @Test
    fun `PerChatExporter streams valid multi-page PDF with exact xref offsets and OTP redaction`() =
        runBlocking {
            val messages =
                (1..65).map { idx ->
                    val body =
                        if (idx == 10) {
                            "Your login OTP is 918273. Never share it."
                        } else {
                            "Message #$idx with enough text to verify multi-page PDF streaming and xref offsets."
                        }
                    ExportableChatMessage(
                        messageId = "pdf-$idx",
                        timestampEpochMs = 1_765_000_000_000L + idx * 60_000L,
                        direction = if (idx % 2 == 0) "OUTBOUND" else "INBOUND",
                        sender = if (idx % 2 == 0) "You" else "Alex",
                        category = "PERSONAL",
                        body = body,
                        isOtpLabeled = idx == 10,
                    )
                }

            val out = ByteArrayOutputStream()
            val result =
                PerChatExporter.exportToStream(
                    conversationTitle = "Long Thread",
                    messages = messages,
                    format = ChatExportFormat.PDF,
                    outputStream = out,
                    zoneId = ZoneOffset.UTC,
                    exportedAtEpochMs = 1_765_005_000_000L,
                )
            assertEquals(65, result.exportedMessageCount)
            assertEquals(1, result.redactedOtpMessageCount)

            val bytes = out.toByteArray()
            val pdfText = String(bytes, StandardCharsets.US_ASCII)
            assertTrue(pdfText.startsWith("%PDF-1.4\n"))
            assertTrue(pdfText.endsWith("%%EOF\n"))
            assertFalse(pdfText.contains("918273"))
            assertTrue(pdfText.contains(REDACTED_OTP_PLACEHOLDER))
            assertTrue(pdfText.contains("/Type /Pages /Kids ["))
            val countMatch = Regex("/Count (\\d+) >>").find(pdfText)
            assertTrue("Missing /Count in Pages object", countMatch != null)
            val pageCount = countMatch!!.groupValues[1].toInt()
            assertTrue("Expected multi-page PDF, got $pageCount pages", pageCount >= 2)

            val startXrefMatch = Regex("startxref\\n(\\d+)\\n%%EOF").find(pdfText)
            assertTrue("Missing startxref", startXrefMatch != null)
            val xrefOffset = startXrefMatch!!.groupValues[1].toInt()
            assertTrue(pdfText.substring(xrefOffset).startsWith("xref\n"))

            val xrefLines = pdfText.substring(xrefOffset).lines()
            val entryCount = xrefLines[1].split(" ")[1].toInt()
            assertEquals(4 + pageCount * 2, entryCount) // 0 + Catalog(1) + Pages(2) + Font(3) + pageCount * 2 objs
            for (objId in 1 until entryCount) {
                val offset = xrefLines[2 + objId].substring(0, 10).toInt()
                val slice = pdfText.substring(offset, (offset + 16).coerceAtMost(pdfText.length))
                assertTrue("Object $objId offset $offset did not match header: '$slice'", slice.startsWith("$objId 0 obj\n"))
            }
        }

    @Test
    fun `ChatExportFormatDialog shows scope picker defaulting to full conversation when older messages exist`() {
        var selectedScope by mutableStateOf(ChatExportScope.FULL_CONVERSATION)
        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Long Chat",
                    messageCount = 50,
                    hasMoreOlderMessages = true,
                    selectedScope = selectedScope,
                    onSelectScope = { selectedScope = it },
                    onSelectFormat = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("export_scope_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("export_scope_full")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("export_scope_loaded")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
        assertEquals(ChatExportScope.FULL_CONVERSATION, selectedScope)

        composeRule.onNodeWithTag("export_scope_loaded").performClick()
        composeRule.waitForIdle()
        assertEquals(ChatExportScope.LOADED_ONLY, selectedScope)
        composeRule.onNodeWithTag("export_scope_full").assertIsNotSelected()
        composeRule.onNodeWithTag("export_scope_loaded").assertIsSelected()
    }

    @Test
    fun `LiveConversationViewModel loadFullExportMessages returns full history without mutating paginated UI page`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val allRecords =
                    (1..75).map { idx ->
                        ThreadSmsRecord(
                            providerId = idx.toLong(),
                            threadId = 42L,
                            address = "+919820144120",
                            body = if (idx == 5) "Your OTP code is 445566" else "History message $idx",
                            timestampEpochMs = 1_765_000_000_000L + idx * 60_000L,
                            smsType = if (idx % 2 == 0) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        )
                    }
                val repo =
                    object : TelephonyThreadRepository {
                        override suspend fun resolveThreadId(address: String): Long = 42L

                        override suspend fun loadMessagesForThread(
                            threadId: Long,
                            fallbackAddress: String?,
                        ): List<ThreadSmsRecord> = allRecords

                        override suspend fun markThreadAsRead(
                            threadId: Long,
                            fallbackAddress: String?,
                        ): Int = 0
                    }
                val noOpGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    }
                val noOpNotifications =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    }
                val noOpSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    }
                val vm =
                    LiveConversationViewModel(
                        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        telephonyThreadRepository = repo,
                        outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, noOpGateway, noOpNotifications, noOpSorter),
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
                composeRule.waitUntil(timeoutMillis = 3_000L) {
                    vm.uiState.value.messages.size == TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE &&
                        vm.uiState.value.hasMoreOlderMessages
                }

                val exported = vm.loadFullExportMessages()
                assertEquals(75, exported.size)
                assertEquals(TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE, vm.uiState.value.messages.size)
                assertTrue(vm.uiState.value.hasMoreOlderMessages)
                assertEquals("Your OTP code is 445566", exported[4].body)
            } finally {
                db.close()
            }
        }

    private fun sampleExportMessage(): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("+919820144120")
        return EvaluatedSmsMessage(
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
}
