package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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
            assertEquals("Family Chat", readCustomGroupName(dao, threadKey))

            val cleared = saveCustomGroupName(dao, threadKey, "   ")
            assertNull(cleared)
            assertNull(readCustomGroupName(dao, threadKey))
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
                    }
                }
            }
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
        composeRule.onNodeWithTag("conversation_menu_export_chat").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_export_format_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_txt").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_csv").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_json").assertIsDisplayed()
        composeRule.onNodeWithTag("export_format_option_pdf").assertIsDisplayed()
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
