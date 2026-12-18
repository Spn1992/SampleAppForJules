package com.mysmsapp.privatesms.feature.backup.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class PlaintextExportFormat(
    val displayName: String,
    val mimeType: String,
    val extension: String,
) {
    TXT("Plain Text (.txt)", "text/plain", "txt"),
    CSV("CSV Spreadsheet (.csv)", "text/csv", "csv"),
    JSON("JSON (.json)", "application/json", "json"),
    PDF("Paginated PDF (.pdf)", "application/pdf", "pdf"),
}

data class PlaintextExportProgress(
    val exportedCount: Int = 0,
    val format: PlaintextExportFormat = PlaintextExportFormat.TXT,
)

data class PlaintextExportResult(
    val exportedCount: Int,
    val format: PlaintextExportFormat,
    val includedVaultAndTrash: Boolean,
)

@Serializable
private data class ExportedJsonMessage(
    val sender: String,
    val timestampIso: String,
    val timestampEpochMs: Long,
    val direction: String,
    val category: String,
    val body: String,
)

/**
 * Streaming plaintext message exporter supporting TXT, RFC 4180 CSV, JSON, and paginated Android
 * [PdfDocument] (zero GPL dependencies).
 *
 * Always applies [OtpRedactionFilter.redactOtps] before writing any plaintext bytes and excludes
 * Private Vault / Recycle Bin messages unless [includeVaultAndTrash] is explicitly `true`.
 */
interface PlaintextPdfWriter {
    fun writePaginatedLines(
        title: String,
        entries: Sequence<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int
}

object AndroidPdfDocumentWriter : PlaintextPdfWriter {
    private const val PDF_PAGE_WIDTH = 595 // A4 points
    private const val PDF_PAGE_HEIGHT = 842
    private const val PDF_MARGIN_X = 36f
    private const val PDF_MARGIN_TOP = 44f
    private const val PDF_MARGIN_BOTTOM = 44f
    private const val PDF_LINE_HEIGHT = 14f
    private const val PDF_MESSAGE_GAP = 8f
    private const val PDF_MAX_CHARS_PER_LINE = 86

    override fun writePaginatedLines(
        title: String,
        entries: Sequence<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int {
        val document = PdfDocument()
        val headerPaint =
            Paint().apply {
                color = Color.BLACK
                textSize = 11f
                isFakeBoldText = true
            }
        val bodyPaint =
            Paint().apply {
                color = Color.DKGRAY
                textSize = 10f
            }

        var pageNumber = 1
        var page = document.startPage(PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pageNumber).create())
        var canvas: Canvas = page.canvas
        var y = PDF_MARGIN_TOP

        canvas.drawText(title, PDF_MARGIN_X, y, headerPaint)
        y += PDF_LINE_HEIGHT * 2f

        var count = 0
        try {
            for ((headerLine, wrappedLines) in entries) {
                val neededHeight = PDF_LINE_HEIGHT * (wrappedLines.size + 2)
                if (y + neededHeight > PDF_PAGE_HEIGHT - PDF_MARGIN_BOTTOM) {
                    document.finishPage(page)
                    pageNumber++
                    page = document.startPage(PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pageNumber).create())
                    canvas = page.canvas
                    y = PDF_MARGIN_TOP
                }

                canvas.drawText(headerLine.take(PDF_MAX_CHARS_PER_LINE), PDF_MARGIN_X, y, headerPaint)
                y += PDF_LINE_HEIGHT
                for (line in wrappedLines) {
                    canvas.drawText(line, PDF_MARGIN_X, y, bodyPaint)
                    y += PDF_LINE_HEIGHT
                }
                y += PDF_MESSAGE_GAP
                count++
                onEntryWritten(count)
            }
            document.finishPage(page)
            document.writeTo(outputStream)
            outputStream.flush()
        } finally {
            document.close()
        }
        return count
    }
}

class PlaintextMessageExporter(
    private val pdfWriter: PlaintextPdfWriter = AndroidPdfDocumentWriter,
) {
    private val json = Json { encodeDefaults = true }

    suspend fun exportStream(
        dataSource: StreamingBackupDataSource,
        format: PlaintextExportFormat,
        outputStream: OutputStream,
        includeVaultAndTrash: Boolean = false,
        onProgress: ((PlaintextExportProgress) -> Unit)? = null,
    ): PlaintextExportResult {
        val messageSequence =
            sequence {
                for (sms in dataSource.smsMessages()) {
                    yield(sms)
                }
                if (includeVaultAndTrash) {
                    for (hidden in dataSource.vaultTrashSmsMessages()) {
                        yield(
                            SmsMessageRecord(
                                address = hidden.address,
                                body = hidden.body,
                                timestampEpochMs = hidden.timestampMillis,
                                isIncoming = hidden.smsType == 1,
                                simSlot = hidden.simSlot ?: 1,
                                category = hidden.storageState,
                                smsType = hidden.smsType,
                            ),
                        )
                    }
                }
            }

        val count =
            when (format) {
                PlaintextExportFormat.TXT -> writeTxt(messageSequence, outputStream, onProgress)
                PlaintextExportFormat.CSV -> writeCsv(messageSequence, outputStream, onProgress)
                PlaintextExportFormat.JSON -> writeJson(messageSequence, outputStream, onProgress)
                PlaintextExportFormat.PDF -> writePdf(messageSequence, outputStream, onProgress)
            }

        return PlaintextExportResult(
            exportedCount = count,
            format = format,
            includedVaultAndTrash = includeVaultAndTrash,
        )
    }

    private suspend fun writeTxt(
        messages: Sequence<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("MySMSApp Plaintext Message Export (OTPs Redacted)\n")
            writer.write("=================================================\n\n")
            for (msg in messages) {
                currentCoroutineContext().ensureActive()
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val timestampIso = formatIsoTimestamp(msg.timestampEpochMs)
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val direction = directionLabel(smsType)
                writer.write("[$timestampIso] [$direction] ${msg.address}\n")
                writer.write("$redactedBody\n\n")
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.TXT))
                }
            }
            writer.flush()
        }
        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.TXT))
        return count
    }

    private suspend fun writeCsv(
        messages: Sequence<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("Timestamp,Direction,Sender,Category,Body\r\n")
            for (msg in messages) {
                currentCoroutineContext().ensureActive()
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val row =
                    listOf(
                        formatIsoTimestamp(msg.timestampEpochMs),
                        directionLabel(smsType),
                        msg.address,
                        msg.category,
                        redactedBody,
                    ).joinToString(",") { escapeCsvField(it) }
                writer.write(row)
                writer.write("\r\n")
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.CSV))
                }
            }
            writer.flush()
        }
        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.CSV))
        return count
    }

    private suspend fun writeJson(
        messages: Sequence<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("{\"format\":\"mysmsapp_plaintext_v1\",\"otpRedacted\":true,\"messages\":[")
            var first = true
            for (msg in messages) {
                currentCoroutineContext().ensureActive()
                if (!first) {
                    writer.write(",")
                }
                first = false
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val item =
                    ExportedJsonMessage(
                        sender = msg.address,
                        timestampIso = formatIsoTimestamp(msg.timestampEpochMs),
                        timestampEpochMs = msg.timestampEpochMs,
                        direction = directionLabel(smsType),
                        category = msg.category,
                        body = OtpRedactionFilter.redactOtps(msg.body),
                    )
                writer.write(json.encodeToString(item))
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.JSON))
                }
            }
            writer.write("]}")
            writer.flush()
        }
        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.JSON))
        return count
    }

    private suspend fun writePdf(
        messages: Sequence<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        val ctx = currentCoroutineContext()
        val entries =
            messages.map { msg ->
                ctx.ensureActive()
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val headerLine = "[${formatIsoTimestamp(msg.timestampEpochMs)}] [${directionLabel(smsType)}] ${msg.address}"
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val wrappedLines = wrapText(redactedBody, maxCharsPerLine = PDF_MAX_CHARS_PER_LINE)
                headerLine to wrappedLines
            }
        val count =
            pdfWriter.writePaginatedLines(
                title = "MySMSApp Plaintext Message Export (OTPs Redacted)",
                entries = entries,
                outputStream = outputStream,
                onEntryWritten = { written ->
                    if (written % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(written, PlaintextExportFormat.PDF))
                    }
                },
            )
        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.PDF))
        return count
    }

    companion object {
        private const val PROGRESS_STEP = 50
        private const val PDF_PAGE_WIDTH = 595 // A4 points
        private const val PDF_PAGE_HEIGHT = 842
        private const val PDF_MARGIN_X = 36f
        private const val PDF_MARGIN_TOP = 44f
        private const val PDF_MARGIN_BOTTOM = 44f
        private const val PDF_LINE_HEIGHT = 14f
        private const val PDF_MESSAGE_GAP = 8f
        private const val PDF_MAX_CHARS_PER_LINE = 86

        private val ISO_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

        internal fun formatIsoTimestamp(epochMs: Long): String =
            Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.UTC).format(ISO_FORMATTER)

        internal fun directionLabel(smsType: Int): String =
            when (smsType) {
                2 -> "SENT"
                3 -> "DRAFT"
                4 -> "OUTBOX"
                5 -> "FAILED"
                6 -> "QUEUED"
                else -> "RECEIVED"
            }

        private val CSV_FORMULA_TRIGGER_CHARS = setOf('=', '+', '-', '@', '\t', '\r')

        internal fun sanitizeCsvFormula(value: String): String {
            if (value.isEmpty()) return value
            val firstChar = value[0]
            val firstNonWhitespace = value.firstOrNull { !it.isWhitespace() }
            val isFormulaTrigger =
                firstChar in CSV_FORMULA_TRIGGER_CHARS ||
                    (firstNonWhitespace != null && firstNonWhitespace in CSV_FORMULA_TRIGGER_CHARS)
            return if (isFormulaTrigger) "'$value" else value
        }

        internal fun escapeCsvField(value: String): String {
            val sanitized = sanitizeCsvFormula(value)
            val needsQuoting = sanitized.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            return if (!needsQuoting) {
                sanitized
            } else {
                "\"${sanitized.replace("\"", "\"\"")}\""
            }
        }

        internal fun wrapText(
            text: String,
            maxCharsPerLine: Int,
        ): List<String> {
            if (text.isEmpty()) return listOf("")
            val lines = mutableListOf<String>()
            for (rawParagraph in text.split('\n')) {
                val paragraph = rawParagraph.trimEnd('\r')
                if (paragraph.length <= maxCharsPerLine) {
                    lines += paragraph
                } else {
                    var start = 0
                    while (start < paragraph.length) {
                        val end = (start + maxCharsPerLine).coerceAtMost(paragraph.length)
                        lines += paragraph.substring(start, end)
                        start = end
                    }
                }
            }
            return lines
        }
    }
}
