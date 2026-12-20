package com.mysmsapp.privatesms.feature.backup.export

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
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
    private const val WINANSI_BULLET_OCTAL = "\\225"
    private const val ASCII_PRINTABLE_MIN = 0x20
    private const val ASCII_PRINTABLE_MAX = 0x7E
    private const val LATIN1_EXTENDED_MIN = 0xA0
    private const val LATIN1_EXTENDED_MAX = 0xFF
    private const val OCTAL_RADIX = 8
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
        val session = StreamingPdfSession(outputStream)
        session.writeDocumentPrologue()
        session.drawBoldLine(title, PDF_MARGIN_TOP)
        var y = PDF_MARGIN_TOP + PDF_LINE_HEIGHT * 2f
        val maxY = PDF_PAGE_HEIGHT - PDF_MARGIN_BOTTOM
        var count = 0

        for ((headerLine, wrappedLines) in entries) {
            val fullEntryHeight = PDF_LINE_HEIGHT * (wrappedLines.size + 1)
            if (shouldBreakBeforeEntry(y = y, fullEntryHeight = fullEntryHeight, maxY = maxY)) {
                session.flushCurrentPage()
                y = PDF_MARGIN_TOP
            }

            session.drawBoldLine(headerLine.take(PDF_MAX_CHARS_PER_LINE), y)
            y += PDF_LINE_HEIGHT
            for (line in wrappedLines) {
                if (y + PDF_LINE_HEIGHT > maxY) {
                    session.flushCurrentPage()
                    y = PDF_MARGIN_TOP
                }
                session.drawBodyLine(line, y)
                y += PDF_LINE_HEIGHT
            }
            y += PDF_MESSAGE_GAP
            count++
            onEntryWritten(count)
        }

        session.flushCurrentPage()
        session.finishDocument()
        return count
    }

    override suspend fun writePaginatedLinesSuspend(
        title: String,
        entries: Flow<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int {
        val session = StreamingPdfSession(outputStream)
        session.writeDocumentPrologue()
        session.drawBoldLine(title, PDF_MARGIN_TOP)
        var y = PDF_MARGIN_TOP + PDF_LINE_HEIGHT * 2f
        val maxY = PDF_PAGE_HEIGHT - PDF_MARGIN_BOTTOM
        var count = 0

        entries.collect { (headerLine, wrappedLines) ->
            currentCoroutineContext().ensureActive()
            val fullEntryHeight = PDF_LINE_HEIGHT * (wrappedLines.size + 1)
            if (shouldBreakBeforeEntry(y = y, fullEntryHeight = fullEntryHeight, maxY = maxY)) {
                session.flushCurrentPage()
                y = PDF_MARGIN_TOP
            }

            session.drawBoldLine(headerLine.take(PDF_MAX_CHARS_PER_LINE), y)
            y += PDF_LINE_HEIGHT
            for (line in wrappedLines) {
                if (y + PDF_LINE_HEIGHT > maxY) {
                    session.flushCurrentPage()
                    y = PDF_MARGIN_TOP
                }
                session.drawBodyLine(line, y)
                y += PDF_LINE_HEIGHT
            }
            y += PDF_MESSAGE_GAP
            count++
            onEntryWritten(count)
        }

        session.flushCurrentPage()
        session.finishDocument()
        return count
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

    private class CountingOutputStream(
        private val delegate: OutputStream,
    ) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() {
            delegate.flush()
        }
    }

    private class StreamingPdfSession(
        rawOutputStream: OutputStream,
    ) {
        private val out = CountingOutputStream(BufferedOutputStream(rawOutputStream, STREAM_BUFFER_BYTES))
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
                    encodeWinAnsiPdfLiteral(text),
                )
            pageBuffer.write(cmd.toByteArray(StandardCharsets.ISO_8859_1))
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
            out.write(text.toByteArray(StandardCharsets.ISO_8859_1))
        }
    }

    internal fun encodeWinAnsiPdfLiteral(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '(' -> sb.append("\\(")
                ')' -> sb.append("\\)")
                '\u2022' -> sb.append(WINANSI_BULLET_OCTAL)
                '\r', '\n', '\t' -> sb.append(' ')
                else -> {
                    val code = ch.code
                    when {
                        code in ASCII_PRINTABLE_MIN..ASCII_PRINTABLE_MAX -> sb.append(ch)
                        code in LATIN1_EXTENDED_MIN..LATIN1_EXTENDED_MAX -> {
                            sb.append('\\')
                            sb.append(code.toString(OCTAL_RADIX).padStart(3, '0'))
                        }
                        else -> sb.append('?')
                    }
                }
            }
        }
        return sb.toString()
    }
}

/**
 * Legacy alias preserved for binary/source compatibility; delegates directly to
 * [StreamingPdfDocumentWriter] so all callers get bounded-memory streaming PDF export.
 */
object AndroidPdfDocumentWriter : PlaintextPdfWriter {
    override fun writePaginatedLines(
        title: String,
        entries: Sequence<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int = StreamingPdfDocumentWriter.writePaginatedLines(title, entries, outputStream, onEntryWritten)

    override suspend fun writePaginatedLinesSuspend(
        title: String,
        entries: Flow<Pair<String, List<String>>>,
        outputStream: OutputStream,
        onEntryWritten: (Int) -> Unit,
    ): Int = StreamingPdfDocumentWriter.writePaginatedLinesSuspend(title, entries, outputStream, onEntryWritten)
}

class PlaintextMessageExporter(
    private val pdfWriter: PlaintextPdfWriter = StreamingPdfDocumentWriter,
) {
    private val json = Json { encodeDefaults = true }
    private val addressNormalizer = SenderAddressNormalizer()

    @Suppress("LongParameterList")
    suspend fun exportStream(
        dataSource: StreamingBackupDataSource,
        format: PlaintextExportFormat,
        outputStream: OutputStream,
        includeVaultAndTrash: Boolean = false,
        threadId: Long? = null,
        threadKey: String? = null,
        onProgress: ((PlaintextExportProgress) -> Unit)? = null,
    ): PlaintextExportResult {
        val filter = ConversationExportFilter.from(threadId, threadKey, addressNormalizer)
        val messageFlow: Flow<SmsMessageRecord> =
            flow {
                dataSource.smsMessages().collect { sms ->
                    currentCoroutineContext().ensureActive()
                    if (filter == null || filter.matchesSms(sms, dataSource)) {
                        emit(sms)
                    }
                }
                if (includeVaultAndTrash) {
                    dataSource.vaultTrashSmsMessages().collect { hidden ->
                        currentCoroutineContext().ensureActive()
                        if (filter == null || filter.matchesVaultTrashSms(hidden)) {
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

        val count =
            when (format) {
                PlaintextExportFormat.TXT -> writeTxt(messageFlow, outputStream, onProgress)
                PlaintextExportFormat.CSV -> writeCsv(messageFlow, outputStream, onProgress)
                PlaintextExportFormat.JSON -> writeJson(messageFlow, outputStream, onProgress)
                PlaintextExportFormat.PDF -> writePdf(messageFlow, outputStream, onProgress)
            }

        return PlaintextExportResult(
            exportedCount = count,
            format = format,
            includedVaultAndTrash = includeVaultAndTrash,
        )
    }

    private class ConversationExportFilter private constructor(
        private val targetThreadId: Long?,
        private val targetNormalizedSender: String?,
        private val invalidThreadKey: Boolean,
        private val normalizer: SenderAddressNormalizer,
    ) {
        fun matchesSms(
            sms: SmsMessageRecord,
            dataSource: StreamingBackupDataSource,
        ): Boolean {
            if (invalidThreadKey) return false
            val resolvedThreadId = sms.providerMessageId?.let { dataSource.smsThreadId(it) }
            if (targetThreadId != null) {
                if (resolvedThreadId != null) {
                    return resolvedThreadId == targetThreadId
                }
                if (targetNormalizedSender == null) {
                    return false
                }
            }
            if (targetNormalizedSender != null) {
                return normalizer.normalize(sms.address) == targetNormalizedSender
            }
            return true
        }

        fun matchesVaultTrashSms(hidden: VaultTrashSmsRecord): Boolean {
            if (invalidThreadKey) return false
            if (targetThreadId != null) {
                val hasThreadId = hidden.threadId > 0L || hidden.originalThreadId > 0L
                if (hasThreadId) {
                    return hidden.threadId == targetThreadId || hidden.originalThreadId == targetThreadId
                }
                if (targetNormalizedSender == null) {
                    return false
                }
            }
            if (targetNormalizedSender != null) {
                return normalizer.normalize(hidden.address) == targetNormalizedSender
            }
            return true
        }

        companion object {
            private const val THREAD_KEY_PREFIX = "thread:"
            private const val SENDER_KEY_PREFIX = "sender:"

            fun from(
                threadId: Long?,
                threadKey: String?,
                normalizer: SenderAddressNormalizer,
            ): ConversationExportFilter? {
                val trimmedKey = threadKey?.trim()?.takeIf { it.isNotEmpty() }
                if (threadId == null && trimmedKey == null) return null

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
                    targetThreadId = resolvedThreadId,
                    targetNormalizedSender = resolvedSender,
                    invalidThreadKey = invalid,
                    normalizer = normalizer,
                )
            }
        }
    }

    private suspend fun writeTxt(
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("MySMSApp Plaintext Message Export (OTPs Redacted)\n")
            writer.write("=================================================\n\n")
            messages.collect { msg ->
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
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("Timestamp,Direction,Sender,Category,Body\r\n")
            messages.collect { msg ->
                currentCoroutineContext().ensureActive()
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
        messages: Flow<SmsMessageRecord>,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
            writer.write("{\"format\":\"mysmsapp_plaintext_v1\",\"otpRedacted\":true,\"messages\":[")
            var first = true
            messages.collect { msg ->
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
                val wrappedLines = wrapText(redactedBody, maxCharsPerLine = PDF_MAX_CHARS_PER_LINE)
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
