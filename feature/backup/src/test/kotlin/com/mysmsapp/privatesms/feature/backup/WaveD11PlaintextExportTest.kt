package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.StreamingPdfDocumentWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WaveD11PlaintextExportTest {
    private fun sampleSms(
        id: Long,
        address: String,
        body: String,
    ): SmsMessageRecord =
        SmsMessageRecord(
            providerMessageId = id,
            address = address,
            timestampEpochMs = 1_766_000_000_000L + id * 1_000L,
            body = body,
            isIncoming = true,
            category = "Personal",
        )

    private fun buildDataSource(
        sms: List<SmsMessageRecord>,
        threadIdBySmsId: Map<Long, Long> = emptyMap(),
        vaultTrash: List<VaultTrashSmsRecord> = emptyList(),
        onSmsYielded: ((Int) -> Unit)? = null,
    ): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = 1_766_000_000_000L

            override fun smsMessages(): Flow<SmsMessageRecord> =
                flow {
                    sms.forEachIndexed { idx, record ->
                        onSmsYielded?.invoke(idx + 1)
                        emit(record)
                    }
                }

            override fun smsThreadId(providerMessageId: Long): Long? = threadIdBySmsId[providerMessageId]

            override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = vaultTrash.asFlow()
        }

    @Test
    fun streamingPdf_writesValidMultiPagePdfWithOtpRedactionAndEscaping() =
        runTest {
            val messages =
                (1L..120L).map { id ->
                    sampleSms(
                        id = id,
                        address = if (id % 2L == 0L) "+919800001111" else "VK-BANK",
                        body = "Message #$id (test \\ parens) Your OTP is 839201 for txn.",
                    )
                }
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)
            val out = ByteArrayOutputStream()
            val progressCounts = mutableListOf<Int>()

            val result =
                exporter.exportStream(
                    dataSource = buildDataSource(messages),
                    format = PlaintextExportFormat.PDF,
                    includeVaultAndTrash = false,
                    outputStream = out,
                    onProgress = { progressCounts += it.exportedCount },
                )

            assertEquals(120, result.exportedCount)
            assertEquals(PlaintextExportFormat.PDF, result.format)
            assertTrue(progressCounts.isNotEmpty())
            assertEquals(120, progressCounts.last())

            val pdfText = out.toString(StandardCharsets.ISO_8859_1.name())
            assertTrue("Expected PDF 1.4 header", pdfText.startsWith("%PDF-1.4\n"))
            assertTrue("Expected xref table", pdfText.contains("\nxref\n"))
            assertTrue("Expected %%EOF trailer", pdfText.trimEnd().endsWith("%%EOF"))

            val pageCountMatch = Regex("/Type /Pages /Kids \\[.*?] /Count (\\d+)").find(pdfText)
            assertTrue("Expected /Pages object with /Count", pageCountMatch != null)
            val pageCount = pageCountMatch!!.groupValues[1].toInt()
            assertTrue("Expected multi-page PDF, got $pageCount", pageCount > 1)

            // OTP must be redacted and rendered using WinAnsi bullet octal (\225)
            assertFalse("Raw OTP leaked into PDF output", pdfText.contains("839201"))
            assertTrue("Expected redacted WinAnsi bullet in PDF", pdfText.contains("\\225"))
            // Parentheses and backslashes must be escaped in PDF string literals
            assertTrue("Expected escaped parens/backslash in PDF", pdfText.contains("\\(test \\\\ parens\\)"))
        }

    @Test
    fun streamingPdf_flushesPagesIncrementallyBeforeSequenceEnds() =
        runTest {
            val bytesWritten = AtomicLong(0L)
            val bytesWrittenBeforeMidpoint = AtomicLong(0L)
            val totalMessages = 400
            val midpoint = 200

            val countingStream =
                object : OutputStream() {
                    override fun write(b: Int) {
                        bytesWritten.incrementAndGet()
                    }

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        bytesWritten.addAndGet(len.toLong())
                    }
                }

            val messages =
                (1L..totalMessages.toLong()).map { id ->
                    sampleSms(
                        id = id,
                        address = "+919800002222",
                        body = "Streaming page check message number $id with enough text to fill lines.",
                    )
                }

            val dataSource =
                buildDataSource(
                    sms = messages,
                    onSmsYielded = { index ->
                        if (index == midpoint) {
                            bytesWrittenBeforeMidpoint.set(bytesWritten.get())
                        }
                    },
                )

            val result =
                PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter).exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.PDF,
                    includeVaultAndTrash = false,
                    outputStream = countingStream,
                )

            assertEquals(totalMessages, result.exportedCount)
            assertTrue(
                "Expected pages to be flushed incrementally before midpoint (got ${bytesWrittenBeforeMidpoint.get()} bytes)",
                bytesWrittenBeforeMidpoint.get() > 0L,
            )
            assertTrue(
                "Expected total PDF bytes (${bytesWritten.get()}) > midpoint bytes (${bytesWrittenBeforeMidpoint.get()})",
                bytesWritten.get() > bytesWrittenBeforeMidpoint.get(),
            )
        }

    @Test
    fun streamingPdf_respectsCooperativeCancellationMidExport() {
        val yielded = AtomicInteger(0)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val messages =
            (1L..500L).map { id ->
                sampleSms(id = id, address = "+919800003333", body = "Message $id")
            }
        val dataSource =
            buildDataSource(
                sms = messages,
                onSmsYielded = { index ->
                    yielded.set(index)
                    if (index == 25) {
                        scope.cancel("User cancelled PDF export")
                    }
                },
            )

        try {
            runBlocking(scope.coroutineContext) {
                PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter).exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.PDF,
                    includeVaultAndTrash = false,
                    outputStream = ByteArrayOutputStream(),
                )
            }
            fail("Expected CancellationException when coroutine is cancelled mid-export")
        } catch (_: CancellationException) {
            assertTrue("Expected export to stop promptly after cancellation, yielded=${yielded.get()}", yielded.get() < 100)
        }
    }

    @Test
    fun perChatExport_filtersByThreadIdAcrossAllFourFormatsWithOtpRedaction() =
        runTest {
            val sms =
                listOf(
                    sampleSms(id = 1L, address = "+919811111111", body = "Alice hello OTP 445566"),
                    sampleSms(id = 2L, address = "+919822222222", body = "Bob secret message"),
                    sampleSms(id = 3L, address = "+919811111111", body = "Alice follow-up"),
                )
            val threadIds = mapOf(1L to 10L, 2L to 20L, 3L to 10L)
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)

            for (format in PlaintextExportFormat.entries) {
                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = buildDataSource(sms, threadIdBySmsId = threadIds),
                        format = format,
                        includeVaultAndTrash = false,
                        outputStream = out,
                        threadId = 10L,
                    )
                assertEquals("Wrong count for $format", 2, result.exportedCount)
                val rendered = out.toString(StandardCharsets.ISO_8859_1.name())
                assertTrue("Expected Alice message in $format", rendered.contains("Alice follow-up"))
                assertFalse("Unexpected Bob message in $format", rendered.contains("Bob secret message"))
                assertFalse("Raw OTP leaked in $format", rendered.contains("445566"))
            }
        }

    @Test
    fun perChatExport_supportsThreadKeySenderAndVaultTrash() =
        runTest {
            val dataSource = buildPerChatTestDataSource()
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)

            val jsonOut = ByteArrayOutputStream()
            val senderResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = true,
                    outputStream = jsonOut,
                    threadKey = "sender:+919811111111",
                )
            assertEquals(2, senderResult.exportedCount)
            val jsonText = jsonOut.toString(StandardCharsets.UTF_8.name())
            assertTrue(jsonText.contains("Primary chat msg"))
            assertTrue(jsonText.contains("Vaulted chat msg"))
            assertFalse(jsonText.contains("Other chat msg"))
            assertFalse(jsonText.contains("Other vaulted msg"))

            val txtOut = ByteArrayOutputStream()
            val threadKeyResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    outputStream = txtOut,
                    threadKey = "thread:42",
                )
            assertEquals(1, threadKeyResult.exportedCount)
            assertTrue(txtOut.toString(StandardCharsets.UTF_8.name()).contains("Primary chat msg"))
        }

    @Test
    fun perChatExport_handlesEmptyFilterAndPreservesFullInboxDefault() =
        runTest {
            val dataSource = buildPerChatTestDataSource()
            val exporter = PlaintextMessageExporter(pdfWriter = StreamingPdfDocumentWriter)

            for (format in PlaintextExportFormat.entries) {
                val emptyOut = ByteArrayOutputStream()
                val emptyResult =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = true,
                        outputStream = emptyOut,
                        threadId = 999_999L,
                    )
                assertEquals(0, emptyResult.exportedCount)
                val emptyText = emptyOut.toString(StandardCharsets.ISO_8859_1.name())
                when (format) {
                    PlaintextExportFormat.JSON ->
                        assertEquals(
                            "{\"format\":\"mysmsapp_plaintext_v1\",\"otpRedacted\":true,\"messages\":[]}",
                            emptyText,
                        )
                    PlaintextExportFormat.CSV ->
                        assertEquals("Timestamp,Direction,Sender,Category,Body\r\n", emptyText)
                    PlaintextExportFormat.PDF -> {
                        assertTrue(emptyText.startsWith("%PDF-1.4\n"))
                        assertTrue(emptyText.trimEnd().endsWith("%%EOF"))
                    }
                    PlaintextExportFormat.TXT -> {
                        assertTrue(emptyText.startsWith("MySMSApp Plaintext Message Export (OTPs Redacted)"))
                        assertFalse(emptyText.contains("Primary chat msg"))
                    }
                    PlaintextExportFormat.XML -> {
                        assertTrue(emptyText.contains("<smses"))
                        assertFalse(emptyText.contains("<sms "))
                        assertFalse(emptyText.contains("<mms "))
                    }
                    PlaintextExportFormat.HTML -> {
                        assertTrue(emptyText.startsWith("<!DOCTYPE html>"))
                        assertTrue(emptyText.contains("Total messages: 0"))
                        assertFalse(emptyText.contains("Primary chat msg"))
                    }
                }
            }

            val fullOut = ByteArrayOutputStream()
            val fullResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.CSV,
                    includeVaultAndTrash = false,
                    outputStream = fullOut,
                )
            assertEquals(2, fullResult.exportedCount)
        }

    private fun buildPerChatTestDataSource(): StreamingBackupDataSource {
        val sms =
            listOf(
                sampleSms(id = 1L, address = "+91 98111-11111", body = "Primary chat msg"),
                sampleSms(id = 2L, address = "+919822222222", body = "Other chat msg"),
            )
        val vault =
            listOf(
                VaultTrashSmsRecord(
                    originalMessageMetaId = 101L,
                    threadId = 42L,
                    address = "+919811111111",
                    storageState = "VAULT",
                    body = "Vaulted chat msg",
                    timestampMillis = 1_766_000_050_000L,
                    createdAtMillis = 1_766_000_050_000L,
                    updatedAtMillis = 1_766_000_050_000L,
                ),
                VaultTrashSmsRecord(
                    originalMessageMetaId = 102L,
                    threadId = 99L,
                    address = "+919822222222",
                    storageState = "TRASH",
                    body = "Other vaulted msg",
                    timestampMillis = 1_766_000_060_000L,
                    createdAtMillis = 1_766_000_060_000L,
                    updatedAtMillis = 1_766_000_060_000L,
                ),
            )
        return buildDataSource(sms = sms, threadIdBySmsId = mapOf(1L to 42L, 2L to 99L), vaultTrash = vault)
    }
}
