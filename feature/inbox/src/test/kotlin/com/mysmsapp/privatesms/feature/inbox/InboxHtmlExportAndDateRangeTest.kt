package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class InboxHtmlExportAndDateRangeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PerChatExporter HTML redacts OTPs before escaping and blocks XSS payloads`() =
        runBlocking {
            val messages =
                listOf(
                    ExportableChatMessage(
                        messageId = "m1",
                        timestampEpochMs = 1_765_000_000_000L,
                        direction = "INBOUND",
                        sender = """<script>alert("sender")</script>""",
                        category = """FINANCE & "OTP"""",
                        body = "Use verification code 551920 to sign in. <img src=x onerror='evil()'>",
                        isOtpLabeled = true,
                    ),
                    ExportableChatMessage(
                        messageId = "m2",
                        timestampEpochMs = 1_765_000_060_000L,
                        direction = "OUTBOUND",
                        sender = "You",
                        category = "PERSONAL",
                        body = "Got it, thanks!",
                    ),
                )
            val out = ByteArrayOutputStream()
            val result =
                PerChatExporter.exportToStream(
                    conversationTitle = """Bank & <Alerts>""",
                    messages = messages,
                    format = ChatExportFormat.HTML,
                    outputStream = out,
                    zoneId = ZoneOffset.UTC,
                    exportedAtEpochMs = 1_765_000_120_000L,
                )

            assertEquals(2, result.exportedMessageCount)
            assertEquals(1, result.redactedOtpMessageCount)
            assertEquals(ChatExportFormat.HTML, result.format)

            val html = out.toString(StandardCharsets.UTF_8.name())
            assertTrue(html.startsWith("<!DOCTYPE html>"))
            assertTrue(html.contains("@media print"))
            assertFalse("OTP must not leak in HTML", html.contains("551920"))
            assertTrue(html.contains(REDACTED_OTP_PLACEHOLDER))
            assertFalse("Zero script tags allowed", html.contains("<script", ignoreCase = true))
            assertFalse("Zero img tags allowed", html.contains("<img", ignoreCase = true))
            assertTrue(html.contains("&lt;script&gt;alert(&quot;sender&quot;)&lt;/script&gt;"))
            assertTrue(html.contains("FINANCE &amp; &quot;OTP&quot;"))
            assertTrue(html.contains("&lt;img src=x onerror=&#39;evil()&#39;&gt;"))
        }

    @Test
    fun `PerChatExporter applies inclusive date range filter across all six formats`() =
        runBlocking {
            val tBefore = 1_765_000_000_000L
            val tStart = 1_765_100_000_000L
            val tEnd = 1_765_200_000_000L
            val tAfter = 1_765_300_000_000L
            val messages =
                listOf(
                    ExportableChatMessage("m0", tBefore, "INBOUND", "Alex", "PERSONAL", "OUTSIDE_BEFORE"),
                    ExportableChatMessage("m1", tStart, "INBOUND", "Alex", "PERSONAL", "INSIDE_START"),
                    ExportableChatMessage("m2", tEnd, "OUTBOUND", "You", "PERSONAL", "INSIDE_END"),
                    ExportableChatMessage("m3", tAfter, "INBOUND", "Alex", "PERSONAL", "OUTSIDE_AFTER"),
                )
            val filter = ExportDateRangeFilter.custom(startEpochMs = tStart, endEpochMs = tEnd)

            for (format in ChatExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    PerChatExporter.exportToStream(
                        conversationTitle = "Alex",
                        messages = messages,
                        format = format,
                        outputStream = out,
                        dateRangeFilter = filter,
                        zoneId = ZoneOffset.UTC,
                        exportedAtEpochMs = tAfter,
                    )
                assertEquals("Expected 2 filtered messages for $format", 2, result.exportedMessageCount)
                val text = out.toString(StandardCharsets.ISO_8859_1.name())
                assertFalse("OUTSIDE_BEFORE leaked in $format", text.contains("OUTSIDE_BEFORE"))
                assertTrue("INSIDE_START missing in $format", text.contains("INSIDE_START"))
                assertTrue("INSIDE_END missing in $format", text.contains("INSIDE_END"))
                assertFalse("OUTSIDE_AFTER leaked in $format", text.contains("OUTSIDE_AFTER"))
            }
        }

    @Test
    fun `ChatExportFormatDialog supports HTML selection, date range presets, and keeps Vault share disabled`() {
        var selectedFormat by mutableStateOf(ChatExportFormat.TXT)
        var selectedDateRange by mutableStateOf(ExportDateRangeFilter.allMessages())
        var confirmed = false

        composeRule.setContent {
            MySmsTheme {
                ChatExportFormatDialog(
                    conversationTitle = "Vault Chat",
                    messageCount = 12,
                    allowShare = false,
                    selectedDelivery = ChatExportDelivery.SHARE,
                    selectedFormat = selectedFormat,
                    onSelectFormat = { selectedFormat = it },
                    selectedDateRange = selectedDateRange,
                    onSelectDateRange = { selectedDateRange = it },
                    onConfirmExport = { confirmed = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_vault_share_disabled_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("export_delivery_share").assertDoesNotExist()

        composeRule.onNodeWithTag("export_format_option_html").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ChatExportFormat.HTML, selectedFormat)
        composeRule.onNodeWithTag("export_format_option_html").assertIsSelected()
        composeRule.onNodeWithTag("export_format_confirm_button").assertTextContains("Save HTML")

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_90_days")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ExportDateRangePreset.LAST_90_DAYS, selectedDateRange.preset)
        assertNotNull(selectedDateRange.startEpochMs)

        composeRule.onNodeWithTag("export_format_confirm_button").performClick()
        composeRule.waitForIdle()
        assertTrue(confirmed)
    }

    @Test
    fun `PerChatExporter HTML formats custom date range header in export zoneId`() =
        runBlocking {
            val kolkata = ZoneId.of("Asia/Kolkata")
            val pickerMar15Utc =
                LocalDate
                    .of(2026, 3, 15)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            val startMs = ExportDateRangeFilter.pickerDayToLocalStartOfDay(pickerMar15Utc, kolkata)
            val endMs = ExportDateRangeFilter.pickerDayToLocalEndOfDay(pickerMar15Utc, kolkata)
            val filter = ExportDateRangeFilter.custom(startEpochMs = startMs, endEpochMs = endMs)
            val messages =
                listOf(
                    ExportableChatMessage("m1", startMs + 60_000L, "INBOUND", "Alex", "PERSONAL", "Early morning IST"),
                )
            val out = ByteArrayOutputStream()

            val result =
                PerChatExporter.exportToStream(
                    conversationTitle = "Alex",
                    messages = messages,
                    format = ChatExportFormat.HTML,
                    outputStream = out,
                    dateRangeFilter = filter,
                    zoneId = kolkata,
                    exportedAtEpochMs = endMs,
                )

            assertEquals(1, result.exportedMessageCount)
            val html = out.toString(StandardCharsets.UTF_8.name())
            assertTrue("Expected local IST date range label in HTML header", html.contains("Mar 15, 2026 – Mar 15, 2026"))
            assertFalse("UTC-shifted date must not appear in HTML header", html.contains("Mar 14, 2026"))
        }
}
