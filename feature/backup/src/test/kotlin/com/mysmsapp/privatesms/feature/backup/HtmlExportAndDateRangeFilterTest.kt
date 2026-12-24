package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.feature.backup.export.OtpRedactionFilter
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.StreamingPdfDocumentWriter
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class HtmlExportAndDateRangeFilterTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun htmlExport_redactsOtpsBeforeEscapingAndPreventsXssAndExcludesVaultByDefault() =
        runTest {
            val sms =
                listOf(
                    sampleSms(
                        id = 1L,
                        address = """<img src=x onerror="alert(1)">""",
                        body = "Your OTP is 739104. <script>alert('xss')</script> & \"quotes\"",
                        timestampEpochMs = 1_765_000_000_000L,
                    ).copy(category = """BANK'S & "ALERTS""""),
                    sampleSms(
                        id = 2L,
                        address = "+15550002222",
                        body = "Sent reply without secrets",
                        timestampEpochMs = 1_765_000_060_000L,
                        isIncoming = false,
                    ),
                )
            val vault =
                listOf(
                    VaultTrashSmsRecord(
                        originalMessageMetaId = 99L,
                        threadId = 7L,
                        address = "VaultContact",
                        storageState = "VAULT",
                        body = "Secret vault message should not leak",
                        timestampMillis = 1_765_000_030_000L,
                        createdAtMillis = 1_765_000_030_000L,
                        updatedAtMillis = 1_765_000_030_000L,
                    ),
                )
            val dataSource = buildTestDataSource(sms = sms, vaultSms = vault)
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)
            val out = ByteArrayOutputStream()

            val result =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.HTML,
                    outputStream = out,
                    includeVaultAndTrash = false,
                )

            assertEquals(2, result.exportedCount)
            assertEquals(PlaintextExportFormat.HTML, result.format)
            assertFalse(result.includedVaultAndTrash)

            val html = out.toString(StandardCharsets.UTF_8.name())
            assertTrue(html.startsWith("<!DOCTYPE html>"))
            assertTrue(html.contains("<style>"))
            assertTrue(html.contains("@media print"))
            assertFalse("OTP must be redacted in HTML export", html.contains("739104"))
            assertTrue(html.contains(OtpRedactionFilter.REDACTED_OTP_MASK))
            assertFalse("Raw script tag must not appear", html.contains("<script", ignoreCase = true))
            assertFalse("Vault message must remain excluded", html.contains("Secret vault message"))
            assertTrue(html.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;"))
            assertTrue(html.contains("&lt;img src=x onerror=&quot;alert(1)&quot;&gt;"))
            assertTrue(html.contains("BANK&#39;S &amp; &quot;ALERTS&quot;"))
            assertTrue(html.contains("Total messages: 2"))
        }

    @Test
    fun inclusiveDateRangeFiltering_appliesAcrossAllSixPlaintextExportFormats() =
        runTest {
            val tBefore = 1_765_000_000_000L
            val tStart = 1_765_100_000_000L
            val tMid = 1_765_200_000_000L
            val tEnd = 1_765_300_000_000L
            val tAfter = 1_765_400_000_000L

            val sms =
                listOf(
                    sampleSms(id = 1L, address = "Alice", body = "BEFORE_BOUND", timestampEpochMs = tBefore),
                    sampleSms(id = 2L, address = "Alice", body = "AT_START_BOUND", timestampEpochMs = tStart),
                    sampleSms(id = 3L, address = "Alice", body = "IN_MIDDLE", timestampEpochMs = tMid, isIncoming = false),
                    sampleSms(id = 4L, address = "Alice", body = "AT_END_BOUND", timestampEpochMs = tEnd),
                    sampleSms(id = 5L, address = "Alice", body = "AFTER_BOUND", timestampEpochMs = tAfter),
                )
            val dataSource = buildTestDataSource(sms = sms)
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)

            for (format in PlaintextExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        startEpochMs = tStart,
                        endEpochMs = tEnd,
                    )
                assertEquals("Expected 3 inclusive messages for $format", 3, result.exportedCount)
                val text = out.toString(StandardCharsets.ISO_8859_1.name())
                assertFalse("BEFORE_BOUND leaked in $format", text.contains("BEFORE_BOUND"))
                assertTrue("AT_START_BOUND missing in $format", text.contains("AT_START_BOUND"))
                assertTrue("IN_MIDDLE missing in $format", text.contains("IN_MIDDLE"))
                assertTrue("AT_END_BOUND missing in $format", text.contains("AT_END_BOUND"))
                assertFalse("AFTER_BOUND leaked in $format", text.contains("AFTER_BOUND"))
            }
        }

    @Test
    fun plaintextExportDialog_allowsSelectingHtmlFormatAndDateRangePreset() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedDateRange: ExportDateRangeFilter? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                    onConfirmPlaintextExportWithDateRange = { format, _, dateRange ->
                        confirmedFormat = format
                        confirmedDateRange = dateRange
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_html").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(PlaintextExportFormat.HTML, confirmedFormat)
        assertNotNull(confirmedDateRange)
        assertEquals(ExportDateRangePreset.LAST_30_DAYS, confirmedDateRange?.preset)
        assertNotNull(confirmedDateRange?.startEpochMs)
    }

    private fun sampleSms(
        id: Long,
        address: String,
        body: String,
        timestampEpochMs: Long,
        isIncoming: Boolean = true,
    ): SmsMessageRecord =
        SmsMessageRecord(
            providerMessageId = id,
            address = address,
            body = body,
            timestampEpochMs = timestampEpochMs,
            isIncoming = isIncoming,
            simSlot = 1,
            category = "PERSONAL",
            smsType = if (isIncoming) 1 else 2,
        )

    private fun buildTestDataSource(
        sms: List<SmsMessageRecord>,
        vaultSms: List<VaultTrashSmsRecord> = emptyList(),
    ): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = 1_765_500_000_000L

            override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

            override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = vaultSms.asFlow()
        }
}
