package com.mysmsapp.privatesms.feature.backup.export

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.HtmlTranscriptMessage
import com.mysmsapp.privatesms.core.common.HtmlTranscriptWriter
import com.mysmsapp.privatesms.core.common.PdfTextEncoder
import com.mysmsapp.privatesms.core.common.XmlExportSupport
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.PlaintextExportQueryFilter
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
import com.mysmsapp.privatesms.feature.backup.worker.TelephonySuppressionFilter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.xmlpull.v1.XmlSerializer
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class PlaintextExportFormat(
    val displayName: String,
    val mimeType: String,
    val extension: String,
    @StringRes val displayNameRes: Int,
) {
    TXT("Plain Text (.txt)", "text/plain", "txt", R.string.backup_plaintext_format_txt),
    CSV("CSV Spreadsheet (.csv)", "text/csv", "csv", R.string.backup_plaintext_format_csv),
    JSON("JSON (.json)", "application/json", "json", R.string.backup_plaintext_format_json),
    PDF("Paginated PDF (.pdf)", "application/pdf", "pdf", R.string.backup_plaintext_format_pdf),
    XML("SMS Backup & Restore XML (.xml)", "application/xml", "xml", R.string.backup_plaintext_format_xml),
    HTML("Web Page (.html)", "text/html", "html", R.string.backup_plaintext_format_html),
}

data class PlaintextExportProgress(
    val exportedCount: Int = 0,
    val format: PlaintextExportFormat = PlaintextExportFormat.TXT,
)

data class PlaintextExportResult(
    val exportedCount: Int,
    val format: PlaintextExportFormat,
    val includedVaultAndTrash: Boolean,
    val abortedNoMatches: Boolean = false,
    val exportedMediaCount: Int = 0,
    val omittedMediaCount: Int = 0,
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
 * Streaming plaintext message exporter supporting TXT, RFC 4180 CSV, JSON, and paginated
 * streaming PDF 1.4 (zero GPL dependencies).
 *
 * Always applies [OtpRedactionFilter.redactOtps] before writing any plaintext bytes and excludes
 * Private Vault / Recycle Bin messages unless `includeVaultAndTrash` is explicitly `true`.
 */
interface PlaintextPdfWriter {
    fun writePaginatedLines(
        title: String,
        entries: Sequence<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int

    suspend fun writePaginatedLinesSuspend(
        title: String,
        entries: Flow<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int = writePaginatedLines(title, entries.toList().asSequence(), outputStream, onEntryWritten)
}

/**
 * Bounded-memory streaming PDF 1.4 writer that flushes each finished page directly to
 * [OutputStream] rather than accumulating all pages in RAM (preventing OOM on 50k–100k+ message
 * exports). Only compact xref byte offsets and page object IDs are retained until trailer write.
 */
object StreamingPdfDocumentWriter : PlaintextPdfWriter {
    private const val PDF_PAGE_WIDTH = 595 // A4 points
    private const val PDF_PAGE_HEIGHT = 842
    private const val PDF_MARGIN_X = 36f
    private const val PDF_MARGIN_TOP = 44f
    private const val PDF_MARGIN_BOTTOM = 44f
    private const val PDF_LINE_HEIGHT = 14f
    private const val PDF_MESSAGE_GAP = 8f
    private const val PDF_MAX_CHARS_PER_LINE = 86
    private const val PDF_HEADER_FONT_SIZE = 11
    private const val PDF_BODY_FONT_SIZE = 10
    private const val STREAM_BUFFER_BYTES = 16 * 1024
    private const val CATALOG_OBJ_ID = 1
    private const val PAGES_OBJ_ID = 2
    private const val FONT_REGULAR_OBJ_ID = 3
    private const val FONT_BOLD_OBJ_ID = 4
    private const val FIRST_PAGE_CONTENT_OBJ_ID = 5
    private const val XREF_INITIAL_CAPACITY = 64

    private val PDF_BINARY_HEADER_BYTES =
        byteArrayOf(
            '%'.code.toByte(),
            0xE2.toByte(),
            0xE3.toByte(),
            0xCF.toByte(),
            0xD3.toByte(),
            '\n'.code.toByte(),
        )

    override fun writePaginatedLines(
        title: String,
        entries: Sequence<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int {
        val paginator = StreamingPdfPaginator(title, outputStream)
        for ((headerLine, wrappedLines) in entries) {
            paginator.writeEntry(headerLine, wrappedLines, onEntryWritten)
        }
        return paginator.finish()
    }

    override suspend fun writePaginatedLinesSuspend(
        title: String,
        entries: Flow<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int {
        val paginator = StreamingPdfPaginator(title, outputStream)
        entries.collect { (headerLine, wrappedLines) ->
            currentCoroutineContext().ensureActive()
            paginator.writeEntry(headerLine, wrappedLines, onEntryWritten)
        }
        return paginator.finish()
    }

    private class StreamingPdfPaginator(
        private val title: String,
        private val outputStream: OutputStream,
    ) {
        private var session: StreamingPdfSession? = null
        private val maxY = PDF_PAGE_HEIGHT - PDF_MARGIN_BOTTOM
        private var y = PDF_MARGIN_TOP + PDF_LINE_HEIGHT * 2f
        private var count = 0

        private fun ensureSession(): StreamingPdfSession =
            session ?: StreamingPdfSession(outputStream).also {
                it.writeDocumentPrologue()
                it.drawBoldLine(title, PDF_MARGIN_TOP)
                session = it
            }

        fun writeEntry(
            headerLine: String,
            wrappedLines: List<String>,
            onEntryWritten: (Int) -> Unit,
        ) {
            val activeSession = ensureSession()
            val fullEntryHeight = PDF_LINE_HEIGHT * (wrappedLines.size + 1)
            if (shouldBreakBeforeEntry(y = y, fullEntryHeight = fullEntryHeight, maxY = maxY)) {
                activeSession.flushCurrentPage()
                y = PDF_MARGIN_TOP
            }

            activeSession.drawBoldLine(headerLine.take(PDF_MAX_CHARS_PER_LINE), y)
            y += PDF_LINE_HEIGHT
            for (line in wrappedLines) {
                if (y + PDF_LINE_HEIGHT > maxY) {
                    activeSession.flushCurrentPage()
                    y = PDF_MARGIN_TOP
                }
                activeSession.drawBodyLine(line, y)
                y += PDF_LINE_HEIGHT
            }
            y += PDF_MESSAGE_GAP
            count++
            onEntryWritten(count)
        }

        fun finish(): Int {
            val activeSession = session ?: return 0
            activeSession.flushCurrentPage()
            activeSession.finishDocument()
            return count
        }
    }

    private fun shouldBreakBeforeEntry(
        y: Float,
        fullEntryHeight: Float,
        maxY: Float,
    ): Boolean {
        if (y <= PDF_MARGIN_TOP || y + fullEntryHeight <= maxY) return false
        val fitsOnSinglePage = fullEntryHeight <= maxY - PDF_MARGIN_TOP
        val fitsMinimumLines = y + PDF_LINE_HEIGHT * 2f <= maxY
        return fitsOnSinglePage || !fitsMinimumLines
    }

    private class StreamingPdfSession(
        rawOutputStream: OutputStream,
    ) {
        private val out =
            CountingOutputStream(
                BufferedOutputStream(rawOutputStream, STREAM_BUFFER_BYTES),
                closeDelegate = false,
            )
        private val pageBuffer = ByteArrayOutputStream(4 * 1024)
        private val pageObjectIds = ArrayList<Int>(XREF_INITIAL_CAPACITY)
        private var xrefOffsets = LongArray(XREF_INITIAL_CAPACITY)
        private var nextObjectId = FIRST_PAGE_CONTENT_OBJ_ID

        fun writeDocumentPrologue() {
            writeAscii("%PDF-1.4\n")
            out.write(PDF_BINARY_HEADER_BYTES)

            writeObject(CATALOG_OBJ_ID, "<< /Type /Catalog /Pages $PAGES_OBJ_ID 0 R >>")
            writeObject(
                FONT_REGULAR_OBJ_ID,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            )
            writeObject(
                FONT_BOLD_OBJ_ID,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>",
            )
            out.flush()
        }

        fun drawBoldLine(
            text: String,
            topDownY: Float,
        ) {
            appendTextCommand(
                fontRef = "/F2",
                fontSize = PDF_HEADER_FONT_SIZE,
                colorCmd = "0 0 0 rg",
                text = text,
                topDownY = topDownY,
            )
        }

        fun drawBodyLine(
            text: String,
            topDownY: Float,
        ) {
            appendTextCommand(
                fontRef = "/F1",
                fontSize = PDF_BODY_FONT_SIZE,
                colorCmd = "0.267 0.267 0.267 rg",
                text = text,
                topDownY = topDownY,
            )
        }

        fun flushCurrentPage() {
            val contentBytes = pageBuffer.toByteArray()
            pageBuffer.reset()

            val contentObjId = nextObjectId++
            val pageObjId = nextObjectId++
            pageObjectIds.add(pageObjId)

            recordOffset(contentObjId, out.bytesWritten)
            writeAscii("$contentObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
            out.write(contentBytes)
            writeAscii("\nendstream\nendobj\n")

            writeObject(
                pageObjId,
                "<< /Type /Page /Parent $PAGES_OBJ_ID 0 R " +
                    "/MediaBox [0 0 $PDF_PAGE_WIDTH $PDF_PAGE_HEIGHT] " +
                    "/Resources << /Font << /F1 $FONT_REGULAR_OBJ_ID 0 R /F2 $FONT_BOLD_OBJ_ID 0 R >> >> " +
                    "/Contents $contentObjId 0 R >>",
            )
            out.flush()
        }

        fun finishDocument() {
            val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
            writeObject(
                PAGES_OBJ_ID,
                "<< /Type /Pages /Kids [$kids] /Count ${pageObjectIds.size} >>",
            )

            val xrefOffset = out.bytesWritten
            val totalObjects = nextObjectId
            writeAscii("xref\n0 $totalObjects\n")
            writeAscii("0000000000 65535 f \n")
            for (objId in 1 until totalObjects) {
                val offset = xrefOffsets[objId]
                writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
            }
            writeAscii(
                "trailer\n<< /Size $totalObjects /Root $CATALOG_OBJ_ID 0 R >>\n" +
                    "startxref\n$xrefOffset\n%%EOF\n",
            )
            out.flush()
        }

        private fun appendTextCommand(
            fontRef: String,
            fontSize: Int,
            colorCmd: String,
            text: String,
            topDownY: Float,
        ) {
            val pdfY = PDF_PAGE_HEIGHT - topDownY
            val cmd =
                String.format(
                    Locale.US,
                    "BT %s %d Tf %s %.1f %.1f Td (%s) Tj ET\n",
                    fontRef,
                    fontSize,
                    colorCmd,
                    PDF_MARGIN_X,
                    pdfY,
                    PdfTextEncoder.encodeWinAnsiPdfLiteral(text),
                )
            pageBuffer.write(cmd.toByteArray(Charsets.ISO_8859_1))
        }

        private fun writeObject(
            objectId: Int,
            body: String,
        ) {
            recordOffset(objectId, out.bytesWritten)
            writeAscii("$objectId 0 obj\n$body\nendobj\n")
        }

        private fun recordOffset(
            objectId: Int,
            offset: Long,
        ) {
            if (objectId >= xrefOffsets.size) {
                val newSize = maxOf(objectId + 1, xrefOffsets.size * 2)
                xrefOffsets = xrefOffsets.copyOf(newSize)
            }
            xrefOffsets[objectId] = offset
        }

        private fun writeAscii(text: String) {
            out.write(text.toByteArray(Charsets.ISO_8859_1))
        }
    }
}

class PlaintextMessageExporter(
    private val pdfWriter: PlaintextPdfWriter = StreamingPdfDocumentWriter,
) {
    private val json = Json { encodeDefaults = true }
    private val addressNormalizer = SenderAddressNormalizer()

    @Suppress("LongParameterList")
    suspend fun countMatchingMessages(
        dataSource: StreamingBackupDataSource,
        format: PlaintextExportFormat = PlaintextExportFormat.TXT,
        includeVaultAndTrash: Boolean = false,
        threadId: Long? = null,
        threadKey: String? = null,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
        isRealVaultExportAuthorized: () -> Boolean = { true },
        includedThreadIds: Set<Long> = emptySet(),
    ): Int {
        val dateRangeFilter = buildOptionalDateRangeFilter(startEpochMs, endEpochMs)
        val filter =
            ConversationExportFilter.from(
                threadId = threadId,
                threadKey = threadKey,
                normalizer = addressNormalizer,
                dateRangeFilter = dateRangeFilter,
                includedThreadIds = includedThreadIds,
            )
        if (filter?.isInvalid == true) {
            return 0
        }
        if (filter == null || filter.canUseLightweightSqlCount) {
            val lightweightCount =
                dataSource.countPlaintextExportMessages(
                    includeMms = format == PlaintextExportFormat.XML,
                    includeVaultAndTrash = includeVaultAndTrash,
                    dateRangeFilter = dateRangeFilter,
                    isRealVaultExportAuthorized = isRealVaultExportAuthorized,
                    threadId = filter?.resolvedThreadId ?: threadId,
                    includedThreadIds = includedThreadIds,
                )
            if (lightweightCount != null) {
                return lightweightCount
            }
        }
        val queryFilter = filter.toQueryFilter(dateRangeFilter)
        val suppressionFilter = loadFallbackSuppressionFilter(dataSource)
        val canStreamVaultAndTrash: () -> Boolean = {
            includeVaultAndTrash && isRealVaultExportAuthorized()
        }
        val smsCount = countMatchingSms(dataSource, queryFilter, filter, suppressionFilter, canStreamVaultAndTrash)
        val mmsCount =
            if (format == PlaintextExportFormat.XML) {
                countMatchingMms(dataSource, queryFilter, filter, suppressionFilter, canStreamVaultAndTrash)
            } else {
                0
            }
        return smsCount + mmsCount
    }

    @Suppress("LongParameterList")
    suspend fun exportStream(
        dataSource: StreamingBackupDataSource,
        format: PlaintextExportFormat,
        outputStream: OutputStream,
        includeVaultAndTrash: Boolean = false,
        threadId: Long? = null,
        threadKey: String? = null,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
        isRealVaultExportAuthorized: () -> Boolean = { true },
        onProgress: ((PlaintextExportProgress) -> Unit)? = null,
        includeMmsMedia: Boolean = true,
        includedThreadIds: Set<Long> = emptySet(),
    ): PlaintextExportResult {
        val dateRangeFilter = buildOptionalDateRangeFilter(startEpochMs, endEpochMs)
        val filter =
            ConversationExportFilter.from(
                threadId = threadId,
                threadKey = threadKey,
                normalizer = addressNormalizer,
                dateRangeFilter = dateRangeFilter,
                includedThreadIds = includedThreadIds,
            )
        if (filter?.isInvalid == true) {
            return PlaintextExportResult(
                exportedCount = 0,
                format = format,
                includedVaultAndTrash = false,
                abortedNoMatches = true,
            )
        }
        val queryFilter = filter.toQueryFilter(dateRangeFilter)
        val suppressionFilter = loadFallbackSuppressionFilter(dataSource)
        var vaultExportAuthorized = false
        val canStreamVaultAndTrash: () -> Boolean = {
            val allowed = includeVaultAndTrash && isRealVaultExportAuthorized()
            if (allowed) {
                vaultExportAuthorized = true
            }
            allowed
        }
        val messageFlow = buildMessageFlow(dataSource, queryFilter, filter, suppressionFilter, canStreamVaultAndTrash)
        val xmlMediaAccumulator = XmlMmsMediaAccumulator()
        val count =
            writeFormattedExport(
                format = format,
                dataSource = dataSource,
                messageFlow = messageFlow,
                queryFilter = queryFilter,
                filter = filter,
                suppressionFilter = suppressionFilter,
                canStreamVaultAndTrash = canStreamVaultAndTrash,
                outputStream = outputStream,
                dateRangeFilter = dateRangeFilter,
                includeMmsMedia = includeMmsMedia,
                xmlMediaAccumulator = xmlMediaAccumulator,
                onProgress = onProgress,
            )
        return PlaintextExportResult(
            exportedCount = count,
            format = format,
            includedVaultAndTrash = count > 0 && vaultExportAuthorized,
            abortedNoMatches = count == 0,
            exportedMediaCount = xmlMediaAccumulator.exportedMediaCount,
            omittedMediaCount = xmlMediaAccumulator.omittedMediaCount,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun writeFormattedExport(
        format: PlaintextExportFormat,
        dataSource: StreamingBackupDataSource,
        messageFlow: Flow<SmsMessageRecord>,
        queryFilter: PlaintextExportQueryFilter,
        filter: ConversationExportFilter?,
        suppressionFilter: TelephonySuppressionFilter,
        canStreamVaultAndTrash: () -> Boolean,
        outputStream: OutputStream,
        dateRangeFilter: ExportDateRangeFilter?,
        includeMmsMedia: Boolean,
        xmlMediaAccumulator: XmlMmsMediaAccumulator,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int =
        when (format) {
            PlaintextExportFormat.TXT -> writeTxt(messageFlow, outputStream, onProgress)
            PlaintextExportFormat.CSV -> writeCsv(messageFlow, outputStream, onProgress)
            PlaintextExportFormat.JSON -> writeJson(messageFlow, outputStream, onProgress)
            PlaintextExportFormat.PDF -> writePdf(messageFlow, outputStream, onProgress)
            PlaintextExportFormat.XML ->
                writeXml(
                    dataSource = dataSource,
                    queryFilter = queryFilter,
                    filter = filter,
                    suppressionFilter = suppressionFilter,
                    canIncludeVaultAndTrash = canStreamVaultAndTrash,
                    outputStream = outputStream,
                    includeMmsMedia = includeMmsMedia,
                    mediaAccumulator = xmlMediaAccumulator,
                    onProgress = onProgress,
                )
            PlaintextExportFormat.HTML ->
                writeHtml(
                    messages = messageFlow,
                    outputStream = outputStream,
                    exportedAtEpochMs = dataSource.createdAtEpochMs,
                    dateRangeLabel = dateRangeFilter?.formatSummaryLabel(),
                    onProgress = onProgress,
                )
        }

    private suspend fun writeTxt(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        var writer: java.io.BufferedWriter? = null
        try {
            messages.collect { msg ->
                currentCoroutineContext().ensureActive()
                val activeWriter =
                    writer ?: outputStream.bufferedWriter(Charsets.UTF_8).also {
                        it.write("MySMSApp Plaintext Message Export (OTPs Redacted)\n")
                        it.write("=================================================\n\n")
                        writer = it
                    }
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val timestampIso = formatIsoTimestamp(msg.timestampEpochMs)
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val direction = directionLabel(smsType)
                activeWriter.write("[$timestampIso] [$direction] ${msg.address}\n")
                activeWriter.write("$redactedBody\n\n")
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.TXT))
                }
            }
            writer?.flush()
        } finally {
            writer?.close()
        }
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.TXT))
        }
        return count
    }

    private suspend fun writeCsv(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        var writer: java.io.BufferedWriter? = null
        try {
            messages.collect { msg ->
                currentCoroutineContext().ensureActive()
                val activeWriter =
                    writer ?: outputStream.bufferedWriter(Charsets.UTF_8).also {
                        it.write("Timestamp,Direction,Sender,Category,Body\r\n")
                        writer = it
                    }
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val row =
                    CsvSanitizer.escapeCsvRow(
                        formatIsoTimestamp(msg.timestampEpochMs),
                        directionLabel(smsType),
                        msg.address,
                        msg.category,
                        redactedBody,
                    )
                activeWriter.write(row)
                activeWriter.write("\r\n")
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.CSV))
                }
            }
            writer?.flush()
        } finally {
            writer?.close()
        }
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.CSV))
        }
        return count
    }

    private suspend fun writeJson(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        var writer: java.io.BufferedWriter? = null
        try {
            var first = true
            messages.collect { msg ->
                currentCoroutineContext().ensureActive()
                val activeWriter =
                    writer ?: outputStream.bufferedWriter(Charsets.UTF_8).also {
                        it.write("{\"format\":\"mysmsapp_plaintext_v1\",\"otpRedacted\":true,\"messages\":[")
                        writer = it
                    }
                if (!first) {
                    activeWriter.write(",")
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
                activeWriter.write(json.encodeToString(item))
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.JSON))
                }
            }
            writer?.let {
                it.write("]}")
                it.flush()
            }
        } finally {
            writer?.close()
        }
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.JSON))
        }
        return count
    }

    private suspend fun writePdf(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        val entries =
            messages.map { msg ->
                currentCoroutineContext().ensureActive()
                val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
                val headerLine = "[${formatIsoTimestamp(msg.timestampEpochMs)}] [${directionLabel(smsType)}] ${msg.address}"
                val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
                val wrappedLines = PdfTextEncoder.wrapLines(redactedBody, maxCharsPerLine = PDF_MAX_CHARS_PER_LINE)
                headerLine to wrappedLines
            }
        val count =
            pdfWriter.writePaginatedLinesSuspend(
                title = "MySMSApp Plaintext Message Export (OTPs Redacted)",
                entries = entries,
                outputStream = outputStream,
                onEntryWritten = { written ->
                    if (written % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(written, PlaintextExportFormat.PDF))
                    }
                },
            )
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.PDF))
        }
        return count
    }

    private suspend fun writeHtml(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        exportedAtEpochMs: Long,
        dateRangeLabel: String?,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        var htmlWriter: HtmlTranscriptWriter? = null
        messages.collect { msg ->
            currentCoroutineContext().ensureActive()
            val activeWriter =
                htmlWriter ?: HtmlTranscriptWriter(outputStream).also {
                    it.writeHeader(
                        title = "MySMSApp Plaintext Message Export (OTPs Redacted)",
                        exportedAtLabel = formatIsoTimestamp(exportedAtEpochMs),
                        dateRangeLabel = dateRangeLabel,
                    )
                    htmlWriter = it
                }
            val smsType = msg.smsType ?: if (msg.isIncoming) 1 else 2
            val direction = directionLabel(smsType)
            val redactedBody = OtpRedactionFilter.redactOtps(msg.body)
            activeWriter.writeMessage(
                HtmlTranscriptMessage(
                    sender = msg.address,
                    timestampLabel = formatIsoTimestamp(msg.timestampEpochMs),
                    direction = direction,
                    category = msg.category,
                    body = redactedBody,
                    isOutgoing = smsType == 2,
                ),
            )
            count++
            if (count % PROGRESS_STEP == 0) {
                onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.HTML))
            }
        }
        htmlWriter?.writeFooter(count)
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.HTML))
        }
        return count
    }

    @Suppress("LongParameterList")
    private suspend fun writeXml(
        dataSource: StreamingBackupDataSource,
        queryFilter: PlaintextExportQueryFilter,
        filter: ConversationExportFilter?,
        suppressionFilter: TelephonySuppressionFilter,
        canIncludeVaultAndTrash: () -> Boolean,
        outputStream: OutputStream,
        includeMmsMedia: Boolean,
        mediaAccumulator: XmlMmsMediaAccumulator,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        val lazySession =
            LazyXmlDocumentSession(
                outputStream = outputStream,
                backupDateEpochMs = dataSource.createdAtEpochMs,
            )

        count =
            XmlSmsRecordWriter.writeAll(
                lazySession = lazySession,
                dataSource = dataSource,
                queryFilter = queryFilter,
                filter = filter,
                suppressionFilter = suppressionFilter,
                canIncludeVaultAndTrash = canIncludeVaultAndTrash,
                initialCount = count,
                progressStep = PROGRESS_STEP,
                onProgress = onProgress,
            )

        count =
            writeXmlMmsRecords(
                lazySession = lazySession,
                dataSource = dataSource,
                queryFilter = queryFilter,
                filter = filter,
                suppressionFilter = suppressionFilter,
                canIncludeVaultAndTrash = canIncludeVaultAndTrash,
                includeMmsMedia = includeMmsMedia,
                mediaAccumulator = mediaAccumulator,
                initialCount = count,
                onProgress = onProgress,
            )

        lazySession.finish()
        if (count > 0) {
            onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
        }
        return count
    }

    @Suppress("LongParameterList")
    private suspend fun writeXmlMmsRecords(
        lazySession: LazyXmlDocumentSession,
        dataSource: StreamingBackupDataSource,
        queryFilter: PlaintextExportQueryFilter,
        filter: ConversationExportFilter?,
        suppressionFilter: TelephonySuppressionFilter,
        canIncludeVaultAndTrash: () -> Boolean,
        includeMmsMedia: Boolean,
        mediaAccumulator: XmlMmsMediaAccumulator,
        initialCount: Int,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = initialCount
        if (!suppressionFilter.failClosed) {
            dataSource.mmsMessagesForPlaintextExport(queryFilter).collect { mms ->
                currentCoroutineContext().ensureActive()
                if (suppressionFilter.isMmsSuppressed(
                        providerPduId = mms.providerMessageId,
                        threadId = mms.threadId,
                        addresses = mms.addresses.map { it.address },
                    )
                ) {
                    return@collect
                }
                val written =
                    (filter == null || filter.matchesMms(mms)) &&
                        XmlElementWriter.writeMms(
                            lazySession = lazySession,
                            mms = mms,
                            includeMmsMedia = includeMmsMedia,
                            accumulator = mediaAccumulator,
                        )
                if (written) {
                    count++
                    if (count % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
        }
        if (canIncludeVaultAndTrash()) {
            dataSource.vaultTrashMmsMessagesForPlaintextExport(queryFilter).collect { hidden ->
                currentCoroutineContext().ensureActive()
                val allowed = canIncludeVaultAndTrash() && (filter == null || filter.matchesVaultTrashMms(hidden))
                val written =
                    allowed &&
                        XmlElementWriter.writeVaultTrashMms(
                            lazySession = lazySession,
                            hidden = hidden,
                            includeMmsMedia = includeMmsMedia,
                            canIncludeVaultAndTrash = canIncludeVaultAndTrash,
                            accumulator = mediaAccumulator,
                        )
                if (written) {
                    count++
                    if (count % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
        }
        return count
    }

    private object XmlSmsRecordWriter {
        @Suppress("LongParameterList")
        suspend fun writeAll(
            lazySession: LazyXmlDocumentSession,
            dataSource: StreamingBackupDataSource,
            queryFilter: PlaintextExportQueryFilter,
            filter: ConversationExportFilter?,
            suppressionFilter: TelephonySuppressionFilter,
            canIncludeVaultAndTrash: () -> Boolean,
            initialCount: Int,
            progressStep: Int,
            onProgress: ((PlaintextExportProgress) -> Unit)?,
        ): Int {
            var count = initialCount
            if (!suppressionFilter.failClosed) {
                count =
                    writePublic(
                        lazySession = lazySession,
                        dataSource = dataSource,
                        queryFilter = queryFilter,
                        filter = filter,
                        suppressionFilter = suppressionFilter,
                        initialCount = count,
                        progressStep = progressStep,
                        onProgress = onProgress,
                    )
            }
            if (canIncludeVaultAndTrash()) {
                count =
                    writeHidden(
                        lazySession = lazySession,
                        dataSource = dataSource,
                        queryFilter = queryFilter,
                        filter = filter,
                        canIncludeVaultAndTrash = canIncludeVaultAndTrash,
                        initialCount = count,
                        progressStep = progressStep,
                        onProgress = onProgress,
                    )
            }
            return count
        }

        @Suppress("LongParameterList")
        private suspend fun writePublic(
            lazySession: LazyXmlDocumentSession,
            dataSource: StreamingBackupDataSource,
            queryFilter: PlaintextExportQueryFilter,
            filter: ConversationExportFilter?,
            suppressionFilter: TelephonySuppressionFilter,
            initialCount: Int,
            progressStep: Int,
            onProgress: ((PlaintextExportProgress) -> Unit)?,
        ): Int {
            var count = initialCount
            dataSource.smsMessagesForPlaintextExport(queryFilter).collect { sms ->
                currentCoroutineContext().ensureActive()
                val resolvedThreadId = sms.providerMessageId?.let { dataSource.smsThreadId(it) }
                if (suppressionFilter.isSmsSuppressed(sms.providerMessageId, resolvedThreadId, sms.address)) {
                    return@collect
                }
                if (filter == null || filter.matchesSms(sms, dataSource)) {
                    XmlElementWriter.writeSms(
                        serializer = lazySession.ensureStarted(),
                        address = sms.address,
                        timestampEpochMs = sms.timestampEpochMs,
                        smsType = sms.smsType ?: if (sms.isIncoming) 1 else 2,
                        isRead = true,
                        simSlot = sms.simSlot,
                        body = sms.body,
                    )
                    count++
                    if (count % progressStep == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
            return count
        }

        @Suppress("LongParameterList")
        private suspend fun writeHidden(
            lazySession: LazyXmlDocumentSession,
            dataSource: StreamingBackupDataSource,
            queryFilter: PlaintextExportQueryFilter,
            filter: ConversationExportFilter?,
            canIncludeVaultAndTrash: () -> Boolean,
            initialCount: Int,
            progressStep: Int,
            onProgress: ((PlaintextExportProgress) -> Unit)?,
        ): Int {
            var count = initialCount
            dataSource.vaultTrashSmsMessagesForPlaintextExport(queryFilter).collect { hidden ->
                currentCoroutineContext().ensureActive()
                if (canIncludeVaultAndTrash() && (filter == null || filter.matchesVaultTrashSms(hidden))) {
                    XmlElementWriter.writeSms(
                        serializer = lazySession.ensureStarted(),
                        address = hidden.address,
                        timestampEpochMs = hidden.timestampMillis,
                        smsType = hidden.smsType,
                        isRead = hidden.isRead,
                        simSlot = hidden.simSlot ?: 1,
                        body = hidden.body,
                    )
                    count++
                    if (count % progressStep == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
            return count
        }
    }

    private class LazyXmlDocumentSession(
        private val outputStream: OutputStream,
        private val backupDateEpochMs: Long,
    ) {
        private var bufferedOut: BufferedOutputStream? = null
        private var serializer: XmlSerializer? = null

        val rawOut: OutputStream
            get() = requireNotNull(bufferedOut) { "LazyXmlDocumentSession must be started before accessing rawOut" }

        fun ensureStarted(): XmlSerializer {
            serializer?.let { return it }
            val out = BufferedOutputStream(outputStream, XML_STREAM_BUFFER_BYTES)
            val created = XmlExportSupport.createXmlSerializer()
            created.setOutput(out, Charsets.UTF_8.name())
            created.startDocument(Charsets.UTF_8.name(), true)
            created.text("\n")
            created.startTag(null, "smses")
            created.attribute(null, "backup_date", backupDateEpochMs.toString())
            created.attribute(null, "generator", "MySMSApp")
            created.text("\n")
            bufferedOut = out
            serializer = created
            return created
        }

        fun finish() {
            val activeSerializer = serializer ?: return
            activeSerializer.endTag(null, "smses")
            activeSerializer.text("\n")
            activeSerializer.endDocument()
            activeSerializer.flush()
            bufferedOut?.flush()
        }
    }

    private object XmlElementWriter {
        suspend fun writeMms(
            lazySession: LazyXmlDocumentSession,
            mms: MmsMessageBackupSource,
            includeMmsMedia: Boolean,
            accumulator: XmlMmsMediaAccumulator,
        ): Boolean =
            writeMmsPayload(
                lazySession = lazySession,
                mms =
                    XmlMmsPayload(
                        timestampEpochMs = mms.timestampEpochMs,
                        messageBox = mms.messageBox,
                        isRead = true,
                        simSlot = mms.simSlot,
                        messageId = mms.messageId,
                        subject = mms.subject,
                        contentType = DEFAULT_MMS_CONTENT_TYPE,
                        addresses = mms.addresses.map { XmlMmsAddr(it.address, it.type, DEFAULT_UTF8_CHARSET) },
                        parts =
                            mms.parts.mapNotNull { part ->
                                if (part.contentType.equals(SMIL_MIME_TYPE, ignoreCase = true)) {
                                    return@mapNotNull null
                                }
                                if (part.inlineText == null && !includeMmsMedia) {
                                    return@mapNotNull null
                                }
                                XmlMmsPartSpec(
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = part.fileName,
                                    contentLocation = part.fileName,
                                    inlineText = part.inlineText,
                                    openBinaryStream = part.openBinaryStream,
                                )
                            },
                    ),
                includeMmsMedia = includeMmsMedia,
                canOpenBinaryStream = { true },
                accumulator = accumulator,
            )

        @Suppress("LongParameterList")
        suspend fun writeVaultTrashMms(
            lazySession: LazyXmlDocumentSession,
            hidden: VaultTrashMmsBackupSource,
            includeMmsMedia: Boolean,
            canIncludeVaultAndTrash: () -> Boolean,
            accumulator: XmlMmsMediaAccumulator,
        ): Boolean =
            writeMmsPayload(
                lazySession = lazySession,
                mms =
                    XmlMmsPayload(
                        timestampEpochMs = hidden.timestampMillis.takeIf { it > 0L } ?: (hidden.pdu.dateSeconds * MILLIS_PER_SECOND),
                        messageBox = hidden.pdu.msgBox,
                        isRead = hidden.isRead,
                        simSlot = hidden.simSlot ?: 1,
                        messageId = hidden.pdu.messageIdHeader,
                        subject = hidden.pdu.subject,
                        contentType = hidden.pdu.contentType.ifBlank { DEFAULT_MMS_CONTENT_TYPE },
                        addresses = hidden.addresses.map { addr -> XmlMmsAddr(addr.address, addr.addrType, addr.charset) },
                        parts =
                            hidden.parts.mapNotNull { part ->
                                if (part.contentType.equals(SMIL_MIME_TYPE, ignoreCase = true)) {
                                    return@mapNotNull null
                                }
                                if (part.textContent == null && !includeMmsMedia) {
                                    return@mapNotNull null
                                }
                                val resolvedName = part.name?.takeIf { it.isNotBlank() } ?: part.fileName.orEmpty()
                                val resolvedCl = part.contentLocation?.takeIf { it.isNotBlank() } ?: resolvedName
                                XmlMmsPartSpec(
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = resolvedName,
                                    contentLocation = resolvedCl,
                                    inlineText = part.textContent,
                                    openBinaryStream = part.openBinaryStream,
                                )
                            },
                    ),
                includeMmsMedia = includeMmsMedia,
                canOpenBinaryStream = canIncludeVaultAndTrash,
                accumulator = accumulator,
            )

        @Suppress("LongParameterList")
        fun writeSms(
            serializer: XmlSerializer,
            address: String,
            timestampEpochMs: Long,
            smsType: Int,
            isRead: Boolean,
            simSlot: Int,
            body: String,
        ) {
            val redactedBody = OtpRedactionFilter.redactOtps(body)
            serializer.text("  ")
            serializer.startTag(null, "sms")
            serializer.attribute(null, "protocol", "0")
            serializer.attribute(null, "address", XmlExportSupport.sanitizeXmlText(address.trim()))
            serializer.attribute(null, "date", timestampEpochMs.toString())
            serializer.attribute(null, "type", smsType.toString())
            serializer.attribute(null, "read", if (isRead) "1" else "0")
            serializer.attribute(null, "status", "-1")
            serializer.attribute(null, "locked", "0")
            serializer.attribute(null, "sub_id", simSlot.coerceAtLeast(1).toString())
            serializer.attribute(null, "body", XmlExportSupport.sanitizeXmlText(redactedBody))
            serializer.endTag(null, "sms")
            serializer.text("\n")
        }

        @Suppress("LongParameterList")
        private suspend fun writeMmsPayload(
            lazySession: LazyXmlDocumentSession,
            mms: XmlMmsPayload,
            includeMmsMedia: Boolean,
            canOpenBinaryStream: () -> Boolean,
            accumulator: XmlMmsMediaAccumulator,
        ): Boolean {
            val validAddrs =
                mms.addresses.filter { addr ->
                    val trimmed = addr.address.trim()
                    trimmed.isNotEmpty() && !trimmed.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)
                }
            if (validAddrs.isEmpty() && mms.parts.isEmpty()) return false

            val serializer = lazySession.ensureStarted()
            serializer.text("  ")
            serializer.startTag(null, "mms")
            serializer.attribute(null, "date", mms.timestampEpochMs.toString())
            serializer.attribute(null, "msg_box", mms.messageBox.toString())
            serializer.attribute(null, "read", if (mms.isRead) "1" else "0")
            serializer.attribute(null, "sub_id", mms.simSlot.coerceAtLeast(1).toString())
            serializer.attribute(null, "ct_t", XmlExportSupport.sanitizeXmlText(mms.contentType))
            mms.messageId?.trim()?.takeIf { it.isNotEmpty() }?.let { mid ->
                serializer.attribute(null, "m_id", XmlExportSupport.sanitizeXmlText(mid))
            }
            mms.subject?.trim()?.takeIf { it.isNotEmpty() }?.let { sub ->
                serializer.attribute(null, "sub", XmlExportSupport.sanitizeXmlText(OtpRedactionFilter.redactOtps(sub)))
            }
            serializer.text("\n")

            XmlMmsPartStreamWriter.writeParts(
                serializer = serializer,
                rawOut = lazySession.rawOut,
                parts = mms.parts,
                includeMmsMedia = includeMmsMedia,
                canOpenBinaryStream = canOpenBinaryStream,
                accumulator = accumulator,
            )
            writeAddrs(serializer, validAddrs)

            serializer.text("  ")
            serializer.endTag(null, "mms")
            serializer.text("\n")
            return true
        }

        private fun writeAddrs(
            serializer: XmlSerializer,
            validAddrs: List<XmlMmsAddr>,
        ) {
            serializer.text("    ")
            serializer.startTag(null, "addrs")
            serializer.text("\n")
            for (addr in validAddrs) {
                serializer.text("      ")
                serializer.startTag(null, "addr")
                serializer.attribute(null, "address", XmlExportSupport.sanitizeXmlText(addr.address.trim()))
                serializer.attribute(null, "type", addr.type.toString())
                serializer.attribute(null, "charset", addr.charset.toString())
                serializer.endTag(null, "addr")
                serializer.text("\n")
            }
            serializer.text("    ")
            serializer.endTag(null, "addrs")
            serializer.text("\n")
        }

        private data class XmlMmsAddr(
            val address: String,
            val type: Int,
            val charset: Int,
        )

        private data class XmlMmsPayload(
            val timestampEpochMs: Long,
            val messageBox: Int,
            val isRead: Boolean,
            val simSlot: Int,
            val messageId: String?,
            val subject: String?,
            val contentType: String,
            val addresses: List<XmlMmsAddr>,
            val parts: List<XmlMmsPartSpec>,
        )
    }

    companion object {
        private const val PROGRESS_STEP = 50
        private const val XML_STREAM_BUFFER_BYTES = 16 * 1024
        private const val DEFAULT_UTF8_CHARSET = 106
        private const val MILLIS_PER_SECOND = 1_000L
        private const val DEFAULT_MMS_CONTENT_TYPE = "application/vnd.wap.multipart.related"
        private const val SMIL_MIME_TYPE = "application/smil"
        private const val INSERT_ADDRESS_TOKEN = "insert-address-token"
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
    }
}

private data class ConversationThreadTargets(
    val targetThreadId: Long?,
    val targetNormalizedSender: String?,
    val includedThreadIds: Set<Long>,
    val invalidThreadKey: Boolean,
)

private class ConversationExportFilter private constructor(
    private val targets: ConversationThreadTargets,
    private val normalizer: SenderAddressNormalizer,
    private val dateRangeFilter: ExportDateRangeFilter?,
) {
    val isInvalid: Boolean
        get() = targets.invalidThreadKey

    val resolvedThreadId: Long?
        get() = targets.targetThreadId

    val canUseLightweightSqlCount: Boolean
        get() = !targets.invalidThreadKey && targets.targetNormalizedSender == null

    fun toQueryFilter(fallbackDateRangeFilter: ExportDateRangeFilter?): PlaintextExportQueryFilter =
        PlaintextExportQueryFilter(
            dateRangeFilter = dateRangeFilter ?: fallbackDateRangeFilter,
            threadId = if (targets.targetNormalizedSender == null) targets.targetThreadId else null,
            includedThreadIds = targets.includedThreadIds,
        )

    private fun matchesTimestamp(timestampEpochMs: Long): Boolean = dateRangeFilter == null || dateRangeFilter.matches(timestampEpochMs)

    private fun matchesIncludedThreadId(threadId: Long?): Boolean =
        targets.includedThreadIds.isEmpty() || (threadId != null && threadId in targets.includedThreadIds)

    private fun matchesIncludedVaultThreadIds(
        threadId: Long,
        originalThreadId: Long,
    ): Boolean {
        if (targets.includedThreadIds.isEmpty()) return true
        val matchesCurrent = threadId > 0L && threadId in targets.includedThreadIds
        val matchesOriginal = originalThreadId > 0L && originalThreadId in targets.includedThreadIds
        return matchesCurrent || matchesOriginal
    }

    fun matchesSms(
        sms: SmsMessageRecord,
        dataSource: StreamingBackupDataSource,
    ): Boolean {
        if (targets.invalidThreadKey || !matchesTimestamp(sms.timestampEpochMs)) return false
        val resolvedThreadId = sms.providerMessageId?.let { dataSource.smsThreadId(it) }
        if (!matchesIncludedThreadId(resolvedThreadId)) return false
        val targetThreadId = targets.targetThreadId
        if (targetThreadId != null) {
            if (resolvedThreadId != null) {
                return resolvedThreadId == targetThreadId
            }
            if (targets.targetNormalizedSender == null) {
                return false
            }
        }
        val targetSender = targets.targetNormalizedSender
        if (targetSender != null) {
            return normalizer.normalize(sms.address) == targetSender
        }
        return true
    }

    fun matchesVaultTrashSms(hidden: VaultTrashSmsRecord): Boolean {
        if (targets.invalidThreadKey || !matchesTimestamp(hidden.timestampMillis)) return false
        if (!matchesIncludedVaultThreadIds(hidden.threadId, hidden.originalThreadId)) return false
        val targetThreadId = targets.targetThreadId
        if (targetThreadId != null) {
            val hasThreadId = hidden.threadId > 0L || hidden.originalThreadId > 0L
            if (hasThreadId) {
                return hidden.threadId == targetThreadId || hidden.originalThreadId == targetThreadId
            }
            if (targets.targetNormalizedSender == null) {
                return false
            }
        }
        val targetSender = targets.targetNormalizedSender
        if (targetSender != null) {
            return normalizer.normalize(hidden.address) == targetSender
        }
        return true
    }

    fun matchesMms(mms: MmsMessageBackupSource): Boolean {
        if (targets.invalidThreadKey || !matchesTimestamp(mms.timestampEpochMs)) return false
        if (!matchesIncludedThreadId(mms.threadId)) return false
        val targetThreadId = targets.targetThreadId
        if (targetThreadId != null) {
            if (mms.threadId != null) {
                return mms.threadId == targetThreadId
            }
            if (targets.targetNormalizedSender == null) {
                return false
            }
        }
        val targetSender = targets.targetNormalizedSender
        if (targetSender != null) {
            return mms.addresses.any { normalizer.normalize(it.address) == targetSender }
        }
        return true
    }

    fun matchesVaultTrashMms(hidden: VaultTrashMmsBackupSource): Boolean {
        val timestampEpochMs =
            hidden.timestampMillis.takeIf { it > 0L } ?: (hidden.pdu.dateSeconds * FILTER_MILLIS_PER_SECOND)
        if (targets.invalidThreadKey || !matchesTimestamp(timestampEpochMs)) return false
        if (!matchesIncludedVaultThreadIds(hidden.threadId, hidden.pdu.originalThreadId)) return false
        val targetThreadId = targets.targetThreadId
        if (targetThreadId != null) {
            val hasThreadId = hidden.threadId > 0L || hidden.pdu.originalThreadId > 0L
            if (hasThreadId) {
                return hidden.threadId == targetThreadId || hidden.pdu.originalThreadId == targetThreadId
            }
            if (targets.targetNormalizedSender == null) {
                return false
            }
        }
        val targetSender = targets.targetNormalizedSender
        if (targetSender != null) {
            val matchesPrimary = normalizer.normalize(hidden.address) == targetSender
            val matchesAddr = hidden.addresses.any { normalizer.normalize(it.address) == targetSender }
            return matchesPrimary || matchesAddr
        }
        return true
    }

    companion object {
        private const val FILTER_MILLIS_PER_SECOND = 1_000L
        private const val THREAD_KEY_PREFIX = "thread:"
        private const val SENDER_KEY_PREFIX = "sender:"

        fun from(
            threadId: Long?,
            threadKey: String?,
            normalizer: SenderAddressNormalizer,
            dateRangeFilter: ExportDateRangeFilter? = null,
            includedThreadIds: Set<Long> = emptySet(),
        ): ConversationExportFilter? {
            val trimmedKey = threadKey?.trim()?.takeIf { it.isNotEmpty() }
            val effectiveDateRange = dateRangeFilter?.takeUnless { it.isUnfiltered }
            val hasThreadFilter = threadId != null || trimmedKey != null || includedThreadIds.isNotEmpty()
            if (!hasThreadFilter && effectiveDateRange == null) {
                return null
            }

            var resolvedThreadId = threadId
            var resolvedSender: String? = null
            var invalid = false

            if (trimmedKey != null) {
                when {
                    trimmedKey.startsWith(THREAD_KEY_PREFIX, ignoreCase = true) -> {
                        val parsedId = trimmedKey.substring(THREAD_KEY_PREFIX.length).trim().toLongOrNull()
                        if (parsedId == null || (resolvedThreadId != null && resolvedThreadId != parsedId)) {
                            invalid = true
                        } else {
                            resolvedThreadId = parsedId
                        }
                    }
                    trimmedKey.startsWith(SENDER_KEY_PREFIX, ignoreCase = true) -> {
                        val normalized = normalizer.normalize(trimmedKey.substring(SENDER_KEY_PREFIX.length))
                        if (normalized.isEmpty()) invalid = true else resolvedSender = normalized
                    }
                    else -> {
                        val normalized = normalizer.normalize(trimmedKey)
                        if (normalized.isEmpty()) invalid = true else resolvedSender = normalized
                    }
                }
            }

            return ConversationExportFilter(
                targets =
                    ConversationThreadTargets(
                        targetThreadId = resolvedThreadId,
                        targetNormalizedSender = resolvedSender,
                        includedThreadIds = includedThreadIds,
                        invalidThreadKey = invalid,
                    ),
                normalizer = normalizer,
                dateRangeFilter = effectiveDateRange,
            )
        }
    }
}

private fun buildOptionalDateRangeFilter(
    startEpochMs: Long?,
    endEpochMs: Long?,
): ExportDateRangeFilter? =
    if (startEpochMs != null || endEpochMs != null) {
        ExportDateRangeFilter.custom(startEpochMs = startEpochMs, endEpochMs = endEpochMs)
    } else {
        null
    }

private fun ConversationExportFilter?.toQueryFilter(fallbackDateRangeFilter: ExportDateRangeFilter?): PlaintextExportQueryFilter =
    this?.toQueryFilter(fallbackDateRangeFilter)
        ?: PlaintextExportQueryFilter(dateRangeFilter = fallbackDateRangeFilter)

private suspend fun loadFallbackSuppressionFilter(dataSource: StreamingBackupDataSource): TelephonySuppressionFilter =
    if (dataSource.filtersSuppressedAndVaultedInPlaintextExport) {
        TelephonySuppressionFilter.EMPTY
    } else {
        TelephonySuppressionFilter.loadFromDataSource(dataSource)
    }

private fun buildMessageFlow(
    dataSource: StreamingBackupDataSource,
    queryFilter: PlaintextExportQueryFilter,
    filter: ConversationExportFilter?,
    suppressionFilter: TelephonySuppressionFilter,
    canStreamVaultAndTrash: () -> Boolean,
): Flow<SmsMessageRecord> =
    flow {
        if (!suppressionFilter.failClosed) {
            dataSource.smsMessagesForPlaintextExport(queryFilter).collect { sms ->
                currentCoroutineContext().ensureActive()
                val resolvedThreadId = sms.providerMessageId?.let { dataSource.smsThreadId(it) }
                if (suppressionFilter.isSmsSuppressed(sms.providerMessageId, resolvedThreadId, sms.address)) {
                    return@collect
                }
                if (filter == null || filter.matchesSms(sms, dataSource)) {
                    emit(sms)
                }
            }
        }
        if (canStreamVaultAndTrash()) {
            dataSource.vaultTrashSmsMessagesForPlaintextExport(queryFilter).collect { hidden ->
                currentCoroutineContext().ensureActive()
                if (canStreamVaultAndTrash() && (filter == null || filter.matchesVaultTrashSms(hidden))) {
                    emit(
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
    }

private suspend fun countMatchingSms(
    dataSource: StreamingBackupDataSource,
    queryFilter: PlaintextExportQueryFilter,
    filter: ConversationExportFilter?,
    suppressionFilter: TelephonySuppressionFilter,
    canStreamVaultAndTrash: () -> Boolean,
): Int {
    var count = 0
    if (!suppressionFilter.failClosed) {
        dataSource.smsMessagesForPlaintextExport(queryFilter).collect { sms ->
            currentCoroutineContext().ensureActive()
            val resolvedThreadId = sms.providerMessageId?.let { dataSource.smsThreadId(it) }
            if (suppressionFilter.isSmsSuppressed(sms.providerMessageId, resolvedThreadId, sms.address)) {
                return@collect
            }
            if (filter == null || filter.matchesSms(sms, dataSource)) {
                count++
            }
        }
    }
    if (canStreamVaultAndTrash()) {
        dataSource.vaultTrashSmsMessagesForPlaintextExport(queryFilter).collect { hidden ->
            currentCoroutineContext().ensureActive()
            if (canStreamVaultAndTrash() && (filter == null || filter.matchesVaultTrashSms(hidden))) {
                count++
            }
        }
    }
    return count
}

private suspend fun countMatchingMms(
    dataSource: StreamingBackupDataSource,
    queryFilter: PlaintextExportQueryFilter,
    filter: ConversationExportFilter?,
    suppressionFilter: TelephonySuppressionFilter,
    canStreamVaultAndTrash: () -> Boolean,
): Int {
    var count = 0
    if (!suppressionFilter.failClosed) {
        dataSource.mmsMessagesForPlaintextExport(queryFilter).collect { mms ->
            currentCoroutineContext().ensureActive()
            if (suppressionFilter.isMmsSuppressed(
                    providerPduId = mms.providerMessageId,
                    threadId = mms.threadId,
                    addresses = mms.addresses.map { it.address },
                )
            ) {
                return@collect
            }
            if (filter == null || filter.matchesMms(mms)) {
                count++
            }
        }
    }
    if (canStreamVaultAndTrash()) {
        dataSource.vaultTrashMmsMessagesForPlaintextExport(queryFilter).collect { hidden ->
            currentCoroutineContext().ensureActive()
            if (canStreamVaultAndTrash() && (filter == null || filter.matchesVaultTrashMms(hidden))) {
                count++
            }
        }
    }
    return count
}
