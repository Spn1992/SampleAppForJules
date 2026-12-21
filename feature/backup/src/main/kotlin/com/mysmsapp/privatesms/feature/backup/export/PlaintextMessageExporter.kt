package com.mysmsapp.privatesms.feature.backup.export

import android.util.Xml
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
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
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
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
    XML("SMS Backup & Restore XML (.xml)", "application/xml", "xml", R.string.backup_plaintext_format_xml),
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
                PlaintextExportFormat.XML ->
                    writeXml(
                        dataSource = dataSource,
                        filter = filter,
                        includeVaultAndTrash = includeVaultAndTrash,
                        outputStream = outputStream,
                        onProgress = onProgress,
                    )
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

        fun matchesMms(mms: MmsMessageBackupSource): Boolean {
            if (invalidThreadKey) return false
            if (targetThreadId != null) {
                if (mms.threadId != null) {
                    return mms.threadId == targetThreadId
                }
                if (targetNormalizedSender == null) {
                    return false
                }
            }
            if (targetNormalizedSender != null) {
                return mms.addresses.any { normalizer.normalize(it.address) == targetNormalizedSender }
            }
            return true
        }

        fun matchesVaultTrashMms(hidden: VaultTrashMmsBackupSource): Boolean {
            if (invalidThreadKey) return false
            if (targetThreadId != null) {
                val hasThreadId = hidden.threadId > 0L || hidden.pdu.originalThreadId > 0L
                if (hasThreadId) {
                    return hidden.threadId == targetThreadId || hidden.pdu.originalThreadId == targetThreadId
                }
                if (targetNormalizedSender == null) {
                    return false
                }
            }
            if (targetNormalizedSender != null) {
                val matchesPrimary = normalizer.normalize(hidden.address) == targetNormalizedSender
                val matchesAddr = hidden.addresses.any { normalizer.normalize(it.address) == targetNormalizedSender }
                return matchesPrimary || matchesAddr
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

    private suspend fun writeXml(
        dataSource: StreamingBackupDataSource,
        filter: ConversationExportFilter?,
        includeVaultAndTrash: Boolean,
        outputStream: OutputStream,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = 0
        val bufferedOut = BufferedOutputStream(outputStream, XML_STREAM_BUFFER_BYTES)
        val serializer = createXmlSerializer()
        serializer.setOutput(bufferedOut, StandardCharsets.UTF_8.name())
        serializer.startDocument(StandardCharsets.UTF_8.name(), true)
        serializer.text("\n")
        serializer.startTag(null, "smses")
        serializer.attribute(null, "backup_date", dataSource.createdAtEpochMs.toString())
        serializer.attribute(null, "generator", "MySMSApp")
        serializer.text("\n")

        count =
            writeXmlSmsRecords(
                serializer = serializer,
                dataSource = dataSource,
                filter = filter,
                includeVaultAndTrash = includeVaultAndTrash,
                initialCount = count,
                onProgress = onProgress,
            )

        count =
            writeXmlMmsRecords(
                serializer = serializer,
                dataSource = dataSource,
                filter = filter,
                includeVaultAndTrash = includeVaultAndTrash,
                initialCount = count,
                onProgress = onProgress,
            )

        serializer.endTag(null, "smses")
        serializer.text("\n")
        serializer.endDocument()
        serializer.flush()
        bufferedOut.flush()
        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
        return count
    }

    @Suppress("LongParameterList")
    private suspend fun writeXmlSmsRecords(
        serializer: XmlSerializer,
        dataSource: StreamingBackupDataSource,
        filter: ConversationExportFilter?,
        includeVaultAndTrash: Boolean,
        initialCount: Int,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = initialCount
        dataSource.smsMessages().collect { sms ->
            currentCoroutineContext().ensureActive()
            if (filter == null || filter.matchesSms(sms, dataSource)) {
                XmlElementWriter.writeSms(
                    serializer = serializer,
                    address = sms.address,
                    timestampEpochMs = sms.timestampEpochMs,
                    smsType = sms.smsType ?: if (sms.isIncoming) 1 else 2,
                    isRead = true,
                    simSlot = sms.simSlot,
                    body = sms.body,
                )
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                }
            }
        }
        if (includeVaultAndTrash) {
            dataSource.vaultTrashSmsMessages().collect { hidden ->
                currentCoroutineContext().ensureActive()
                if (filter == null || filter.matchesVaultTrashSms(hidden)) {
                    XmlElementWriter.writeSms(
                        serializer = serializer,
                        address = hidden.address,
                        timestampEpochMs = hidden.timestampMillis,
                        smsType = hidden.smsType,
                        isRead = hidden.isRead,
                        simSlot = hidden.simSlot ?: 1,
                        body = hidden.body,
                    )
                    count++
                    if (count % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
        }
        return count
    }

    @Suppress("LongParameterList")
    private suspend fun writeXmlMmsRecords(
        serializer: XmlSerializer,
        dataSource: StreamingBackupDataSource,
        filter: ConversationExportFilter?,
        includeVaultAndTrash: Boolean,
        initialCount: Int,
        onProgress: ((PlaintextExportProgress) -> Unit)?,
    ): Int {
        var count = initialCount
        dataSource.mmsMessages().collect { mms ->
            currentCoroutineContext().ensureActive()
            if ((filter == null || filter.matchesMms(mms)) && XmlElementWriter.writeMms(serializer, mms)) {
                count++
                if (count % PROGRESS_STEP == 0) {
                    onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                }
            }
        }
        if (includeVaultAndTrash) {
            dataSource.vaultTrashMmsMessages().collect { hidden ->
                currentCoroutineContext().ensureActive()
                if ((filter == null || filter.matchesVaultTrashMms(hidden)) && XmlElementWriter.writeVaultTrashMms(serializer, hidden)) {
                    count++
                    if (count % PROGRESS_STEP == 0) {
                        onProgress?.invoke(PlaintextExportProgress(count, PlaintextExportFormat.XML))
                    }
                }
            }
        }
        return count
    }

    private object XmlElementWriter {
        fun writeMms(
            serializer: XmlSerializer,
            mms: MmsMessageBackupSource,
        ): Boolean =
            writeMmsPayload(
                serializer = serializer,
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
                        textParts =
                            mms.parts.mapNotNull { part ->
                                val inline = part.inlineText ?: return@mapNotNull null
                                if (part.contentType.equals(SMIL_MIME_TYPE, ignoreCase = true)) {
                                    return@mapNotNull null
                                }
                                XmlMmsTextPart(
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = part.fileName,
                                    text = inline,
                                )
                            },
                    ),
            )

        fun writeVaultTrashMms(
            serializer: XmlSerializer,
            hidden: VaultTrashMmsBackupSource,
        ): Boolean =
            writeMmsPayload(
                serializer = serializer,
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
                        textParts =
                            hidden.parts.mapNotNull { part ->
                                val text = part.textContent ?: return@mapNotNull null
                                if (part.contentType.equals(SMIL_MIME_TYPE, ignoreCase = true)) {
                                    return@mapNotNull null
                                }
                                XmlMmsTextPart(
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = part.name ?: part.fileName.orEmpty(),
                                    text = text,
                                )
                            },
                    ),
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
            serializer.attribute(null, "address", sanitizeXmlText(address.trim()))
            serializer.attribute(null, "date", timestampEpochMs.toString())
            serializer.attribute(null, "type", smsType.toString())
            serializer.attribute(null, "read", if (isRead) "1" else "0")
            serializer.attribute(null, "status", "-1")
            serializer.attribute(null, "locked", "0")
            serializer.attribute(null, "sub_id", simSlot.coerceAtLeast(1).toString())
            serializer.attribute(null, "body", sanitizeXmlText(redactedBody))
            serializer.endTag(null, "sms")
            serializer.text("\n")
        }

        private fun writeMmsPayload(
            serializer: XmlSerializer,
            mms: XmlMmsPayload,
        ): Boolean {
            val validAddrs =
                mms.addresses.filter { addr ->
                    val trimmed = addr.address.trim()
                    trimmed.isNotEmpty() && !trimmed.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)
                }
            if (validAddrs.isEmpty() && mms.textParts.isEmpty()) return false

            serializer.text("  ")
            serializer.startTag(null, "mms")
            serializer.attribute(null, "date", mms.timestampEpochMs.toString())
            serializer.attribute(null, "msg_box", mms.messageBox.toString())
            serializer.attribute(null, "read", if (mms.isRead) "1" else "0")
            serializer.attribute(null, "sub_id", mms.simSlot.coerceAtLeast(1).toString())
            serializer.attribute(null, "ct_t", sanitizeXmlText(mms.contentType))
            mms.messageId?.trim()?.takeIf { it.isNotEmpty() }?.let { mid ->
                serializer.attribute(null, "m_id", sanitizeXmlText(mid))
            }
            mms.subject?.trim()?.takeIf { it.isNotEmpty() }?.let { sub ->
                serializer.attribute(null, "sub", sanitizeXmlText(OtpRedactionFilter.redactOtps(sub)))
            }
            serializer.text("\n")

            writeParts(serializer, mms.textParts)
            writeAddrs(serializer, validAddrs)

            serializer.text("  ")
            serializer.endTag(null, "mms")
            serializer.text("\n")
            return true
        }

        private fun writeParts(
            serializer: XmlSerializer,
            textParts: List<XmlMmsTextPart>,
        ) {
            serializer.text("    ")
            serializer.startTag(null, "parts")
            serializer.text("\n")
            for (part in textParts) {
                val redactedText = OtpRedactionFilter.redactOtps(part.text)
                serializer.text("      ")
                serializer.startTag(null, "part")
                serializer.attribute(null, "seq", part.seq.toString())
                serializer.attribute(null, "ct", sanitizeXmlText(part.contentType))
                part.name.trim().takeIf { it.isNotEmpty() }?.let { name ->
                    serializer.attribute(null, "name", sanitizeXmlText(name))
                }
                serializer.attribute(null, "text", sanitizeXmlText(redactedText))
                serializer.endTag(null, "part")
                serializer.text("\n")
            }
            serializer.text("    ")
            serializer.endTag(null, "parts")
            serializer.text("\n")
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
                serializer.attribute(null, "address", sanitizeXmlText(addr.address.trim()))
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

        private data class XmlMmsTextPart(
            val seq: Int,
            val contentType: String,
            val name: String,
            val text: String,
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
            val textParts: List<XmlMmsTextPart>,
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
        private const val XML_VALID_BMP_MIN = 0x20
        private const val XML_VALID_BMP_MAX = 0xD7FF
        private const val XML_VALID_PRIVATE_MIN = 0xE000
        private const val XML_VALID_PRIVATE_MAX = 0xFFFD
        private const val PDF_PAGE_WIDTH = 595 // A4 points
        private const val PDF_PAGE_HEIGHT = 842
        private const val PDF_MARGIN_X = 36f
        private const val PDF_MARGIN_TOP = 44f
        private const val PDF_MARGIN_BOTTOM = 44f
        private const val PDF_LINE_HEIGHT = 14f
        private const val PDF_MESSAGE_GAP = 8f
        private const val PDF_MAX_CHARS_PER_LINE = 86

        private val ISO_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

        /**
         * Strips characters illegal in XML 1.0 (control characters other than TAB/LF/CR, lone
         * UTF-16 surrogates, and U+FFFE/U+FFFF) while preserving all valid Unicode including emoji.
         */
        internal fun sanitizeXmlText(input: String): String {
            if (input.isEmpty()) return input
            val sb = StringBuilder(input.length)
            var index = 0
            while (index < input.length) {
                val ch = input[index]
                if (Character.isHighSurrogate(ch)) {
                    if (index + 1 < input.length && Character.isLowSurrogate(input[index + 1])) {
                        sb.append(ch)
                        sb.append(input[index + 1])
                        index += 2
                    } else {
                        index += 1
                    }
                    continue
                }
                if (Character.isLowSurrogate(ch)) {
                    index += 1
                    continue
                }
                val code = ch.code
                val valid =
                    code == 0x09 ||
                        code == 0x0A ||
                        code == 0x0D ||
                        code in XML_VALID_BMP_MIN..XML_VALID_BMP_MAX ||
                        code in XML_VALID_PRIVATE_MIN..XML_VALID_PRIVATE_MAX
                if (valid) {
                    sb.append(ch)
                }
                index += 1
            }
            return sb.toString()
        }

        private fun createXmlSerializer(): XmlSerializer =
            runCatching { Xml.newSerializer() }.getOrNull() ?: FallbackStreamingXmlSerializer()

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

/**
 * Minimal UTF-8 streaming [XmlSerializer] fallback used ONLY when running plain non-Robolectric
 * JVM unit tests where `android.util.Xml.newSerializer()` is stubbed out. On Android devices and
 * Robolectric tests, `Xml.newSerializer()` is always used directly.
 */
@Suppress("TooManyFunctions")
private class FallbackStreamingXmlSerializer : XmlSerializer {
    private var writer: BufferedWriter? = null
    private var openTagPending = false

    override fun setOutput(
        os: OutputStream,
        encoding: String?,
    ) {
        val charset =
            encoding?.let {
                java.nio.charset.Charset
                    .forName(it)
            } ?: StandardCharsets.UTF_8
        writer = BufferedWriter(OutputStreamWriter(os, charset))
    }

    override fun setOutput(writer: Writer) {
        this.writer = if (writer is BufferedWriter) writer else BufferedWriter(writer)
    }

    override fun startDocument(
        encoding: String?,
        standalone: Boolean?,
    ) {
        val enc = encoding ?: StandardCharsets.UTF_8.name()
        val standaloneAttr = standalone?.let { if (it) " standalone='yes'" else " standalone='no'" }.orEmpty()
        writer?.write("<?xml version='1.0' encoding='$enc'$standaloneAttr ?>")
    }

    override fun endDocument() {
        closeOpenTagIfNeeded()
        writer?.flush()
    }

    override fun startTag(
        namespace: String?,
        name: String,
    ): XmlSerializer {
        closeOpenTagIfNeeded()
        writer?.write("<")
        writer?.write(name)
        openTagPending = true
        return this
    }

    override fun attribute(
        namespace: String?,
        name: String,
        value: String,
    ): XmlSerializer {
        writer?.write(" ")
        writer?.write(name)
        writer?.write("=\"")
        writeEscapedAttribute(value)
        writer?.write("\"")
        return this
    }

    override fun endTag(
        namespace: String?,
        name: String,
    ): XmlSerializer {
        if (openTagPending) {
            writer?.write(" />")
            openTagPending = false
        } else {
            writer?.write("</")
            writer?.write(name)
            writer?.write(">")
        }
        return this
    }

    override fun text(text: String): XmlSerializer {
        closeOpenTagIfNeeded()
        for (ch in text) {
            when (ch) {
                '&' -> writer?.write("&amp;")
                '<' -> writer?.write("&lt;")
                '>' -> writer?.write("&gt;")
                else -> writer?.write(ch.code)
            }
        }
        return this
    }

    override fun flush() {
        writer?.flush()
    }

    private fun closeOpenTagIfNeeded() {
        if (openTagPending) {
            writer?.write(">")
            openTagPending = false
        }
    }

    private fun writeEscapedAttribute(value: String) {
        for (ch in value) {
            when (ch) {
                '&' -> writer?.write("&amp;")
                '<' -> writer?.write("&lt;")
                '>' -> writer?.write("&gt;")
                '"' -> writer?.write("&quot;")
                '\'' -> writer?.write("&apos;")
                '\n' -> writer?.write("&#10;")
                '\r' -> writer?.write("&#13;")
                '\t' -> writer?.write("&#9;")
                else -> writer?.write(ch.code)
            }
        }
    }

    override fun setFeature(
        name: String,
        state: Boolean,
    ) = Unit

    override fun getFeature(name: String): Boolean = false

    override fun setProperty(
        name: String,
        value: Any?,
    ) = Unit

    override fun getProperty(name: String): Any? = null

    override fun setPrefix(
        prefix: String,
        namespace: String,
    ) = Unit

    override fun getPrefix(
        namespace: String,
        generatePrefix: Boolean,
    ): String? = null

    override fun getDepth(): Int = 0

    override fun getNamespace(): String? = null

    override fun getName(): String? = null

    override fun text(
        buf: CharArray,
        start: Int,
        len: Int,
    ): XmlSerializer = text(String(buf, start, len))

    override fun cdsect(text: String) = Unit

    override fun entityRef(text: String) = Unit

    override fun processingInstruction(text: String) = Unit

    override fun comment(text: String) = Unit

    override fun docdecl(text: String) = Unit

    override fun ignorableWhitespace(text: String) = Unit
}
