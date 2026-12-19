package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ChatExportFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
) {
    TXT("TXT", "txt", "text/plain"),
    CSV("CSV", "csv", "text/csv"),
    JSON("JSON", "json", "application/json"),
    PDF("PDF", "pdf", "application/pdf"),
}

data class CreateExportDocumentRequest(
    val format: ChatExportFormat,
    val fileName: String,
)

/**
 * Storage Access Framework contract delegating to [ActivityResultContracts.CreateDocument]
 * with the exact MIME type for the chosen [ChatExportFormat] (zero new permissions).
 */
class CreateChatExportDocumentContract : ActivityResultContract<CreateExportDocumentRequest, Uri?>() {
    override fun createIntent(
        context: Context,
        input: CreateExportDocumentRequest,
    ): Intent = ActivityResultContracts.CreateDocument(input.format.mimeType).createIntent(context, input.fileName)

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

data class ExportableChatMessage(
    val messageId: String,
    val timestampEpochMs: Long,
    val direction: String,
    val sender: String,
    val category: String,
    val body: String,
    val isOtpLabeled: Boolean = false,
)

data class ChatExportResult(
    val exportedMessageCount: Int,
    val redactedOtpMessageCount: Int,
    val format: ChatExportFormat,
)

private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[^A-Za-z0-9._-]+")
private val MULTI_UNDERSCORE_REGEX = Regex("_+")
private val FALLBACK_OTP_DIGIT_RUN_REGEX = Regex("\\b\\d{4,8}\\b")
private val EXPORT_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

const val REDACTED_OTP_PLACEHOLDER = "[REDACTED OTP]"

/**
 * Builds a sanitized default filename combining the conversation name and date.
 */
fun buildSanitizedExportFilename(
    conversationTitle: String,
    format: ChatExportFormat,
    date: LocalDate = LocalDate.now(),
): String {
    val sanitizedTitle =
        conversationTitle
            .trim()
            .replace(UNSAFE_FILENAME_CHARS_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_', '.')
            .take(48)
            .ifEmpty { "conversation" }
    val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
    return "${sanitizedTitle}_$dateStr.${format.extension}"
}

/**
 * Mandatory OTP redaction applied before writing any export bytes.
 */
fun redactOtpForExport(
    body: String,
    isOtpLabeled: Boolean = false,
): Pair<String, Boolean> {
    if (body.isBlank()) return body to false
    var redacted = body
    var didRedact = false

    val extracted = OtpCodeExtractor.extractOtpCode(body)
    if (extracted != null) {
        redacted = redacted.replace(extracted, REDACTED_OTP_PLACEHOLDER)
        didRedact = true
    } else if (isOtpLabeled) {
        val replaced = FALLBACK_OTP_DIGIT_RUN_REGEX.replace(redacted, REDACTED_OTP_PLACEHOLDER)
        if (replaced != redacted) {
            redacted = replaced
            didRedact = true
        }
    }

    return redacted to didRedact
}

fun buildExportableChatMessages(
    messages: List<EvaluatedSmsMessage>,
    outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
    senderDisplayNamesByAddress: Map<String, String> = emptyMap(),
): List<ExportableChatMessage> =
    messages.map { item ->
        val isOutbound = outboundMetaByMessageId.containsKey(item.sms.messageId)
        val rawSender = item.sms.sender.trim()
        val displaySender =
            if (isOutbound) {
                "You"
            } else {
                senderDisplayNamesByAddress[rawSender]
                    ?: rawSender.ifEmpty { "Unknown" }
            }
        ExportableChatMessage(
            messageId = item.sms.messageId,
            timestampEpochMs = item.sms.timestampEpochMs,
            direction = if (isOutbound) "OUTBOUND" else "INBOUND",
            sender = displaySender,
            category = item.decision.category.name,
            body = item.sms.body,
            isOtpLabeled = MessageLabel.OTP in item.decision.labels,
        )
    }

/**
 * Self-contained streaming per-chat exporter inside `feature/inbox` (zero dependency on
 * `:feature:backup`, keeping both `offline` and `standard` flavors clean).
 */
object PerChatExporter {
    @Suppress("LongParameterList")
    suspend fun exportToUri(
        context: Context,
        uri: Uri,
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        format: ChatExportFormat,
        zoneId: ZoneId = ZoneId.systemDefault(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ChatExportResult =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val resolver = context.contentResolver
            val outputStream =
                resolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("Unable to open output stream for export URI")
            try {
                outputStream.use { stream ->
                    exportToStream(
                        conversationTitle = conversationTitle,
                        messages = messages,
                        format = format,
                        outputStream = stream,
                        zoneId = zoneId,
                        exportedAtEpochMs = exportedAtEpochMs,
                        ioDispatcher = ioDispatcher,
                    )
                }
            } catch (cancel: CancellationException) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw cancel
            } catch (error: IOException) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw error
            } catch (error: SecurityException) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw error
            } catch (error: IllegalStateException) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw error
            }
        }

    @Suppress("LongParameterList")
    suspend fun exportToStream(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        format: ChatExportFormat,
        outputStream: OutputStream,
        zoneId: ZoneId = ZoneId.systemDefault(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ChatExportResult =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            when (format) {
                ChatExportFormat.TXT -> streamTxt(conversationTitle, messages, outputStream, zoneId, exportedAtEpochMs)
                ChatExportFormat.CSV -> streamCsv(messages, outputStream, zoneId)
                ChatExportFormat.JSON -> streamJson(conversationTitle, messages, outputStream, zoneId, exportedAtEpochMs)
                ChatExportFormat.PDF -> streamPdf(conversationTitle, messages, outputStream, zoneId, exportedAtEpochMs)
            }
        }

    private suspend fun streamTxt(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val writer = BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8))
        val exportedDate = PerChatExportFormatters.formatTimestamp(exportedAtEpochMs, zoneId)
        writer.write("Conversation: $conversationTitle\n")
        writer.write("Exported: $exportedDate\n")
        writer.write("Messages: ${messages.size}\n")
        writer.write("Note: One-time passwords (OTPs) are redacted for security.\n")
        writer.write("---\n")

        var redactedCount = 0
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val ts = PerChatExportFormatters.formatTimestamp(message.timestampEpochMs, zoneId)
            writer.write("[$ts] ${message.sender}: $safeBody\n")
        }
        writer.flush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.TXT)
    }

    private suspend fun streamCsv(
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
    ): ChatExportResult {
        val writer = BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8))
        writer.write("timestamp_ms,timestamp_iso,direction,sender,category,body\n")

        var redactedCount = 0
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val isoTs =
                if (message.timestampEpochMs > 0L) {
                    Instant
                        .ofEpochMilli(message.timestampEpochMs)
                        .atZone(zoneId)
                        .toOffsetDateTime()
                        .toString()
                } else {
                    ""
                }
            writer.write(
                listOf(
                    message.timestampEpochMs.toString(),
                    PerChatExportFormatters.escapeCsvField(isoTs),
                    PerChatExportFormatters.escapeCsvField(message.direction),
                    PerChatExportFormatters.escapeCsvField(message.sender),
                    PerChatExportFormatters.escapeCsvField(message.category),
                    PerChatExportFormatters.escapeCsvField(safeBody),
                ).joinToString(","),
            )
            writer.write("\n")
        }
        writer.flush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.CSV)
    }

    private suspend fun streamJson(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val writer = BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8))
        writer.write("{\n")
        writer.write("  \"conversationTitle\": \"${PerChatExportFormatters.escapeJsonString(conversationTitle)}\",\n")
        writer.write("  \"exportedAtEpochMs\": $exportedAtEpochMs,\n")
        writer.write("  \"otpRedacted\": true,\n")
        writer.write("  \"messageCount\": ${messages.size},\n")
        writer.write("  \"messages\": [\n")

        var redactedCount = 0
        messages.forEachIndexed { index, message ->
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val isoTs =
                if (message.timestampEpochMs > 0L) {
                    Instant
                        .ofEpochMilli(message.timestampEpochMs)
                        .atZone(zoneId)
                        .toOffsetDateTime()
                        .toString()
                } else {
                    ""
                }
            writer.write("    {")
            writer.write("\"id\":\"${PerChatExportFormatters.escapeJsonString(message.messageId)}\",")
            writer.write("\"timestampEpochMs\":${message.timestampEpochMs},")
            writer.write("\"timestampIso\":\"${PerChatExportFormatters.escapeJsonString(isoTs)}\",")
            writer.write("\"direction\":\"${PerChatExportFormatters.escapeJsonString(message.direction)}\",")
            writer.write("\"sender\":\"${PerChatExportFormatters.escapeJsonString(message.sender)}\",")
            writer.write("\"category\":\"${PerChatExportFormatters.escapeJsonString(message.category)}\",")
            writer.write("\"body\":\"${PerChatExportFormatters.escapeJsonString(safeBody)}\"")
            writer.write("}")
            if (index < messages.lastIndex) writer.write(",")
            writer.write("\n")
        }
        writer.write("  ]\n")
        writer.write("}\n")
        writer.flush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.JSON)
    }

    /**
     * Streams a valid multi-page PDF 1.4 document with Helvetica Type1 text and zero external deps.
     */
    private suspend fun streamPdf(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val lines = ArrayList<String>(messages.size * 2 + 5)
        lines += "Conversation: $conversationTitle"
        lines += "Exported: ${PerChatExportFormatters.formatTimestamp(exportedAtEpochMs, zoneId)} | Messages: ${messages.size}"
        lines += "Note: One-time passwords (OTPs) are redacted for security."
        lines += "----------------------------------------------------------------"

        var redactedCount = 0
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val ts = PerChatExportFormatters.formatTimestamp(message.timestampEpochMs, zoneId)
            val entryText = "[$ts] ${message.sender}: $safeBody"
            lines += PerChatExportFormatters.wrapPdfLines(entryText, maxCharsPerLine = 84)
        }

        val linesPerPage = 48
        val pages = if (lines.isEmpty()) listOf(listOf("")) else lines.chunked(linesPerPage)
        val buffered = BufferedOutputStream(outputStream)
        val raw = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()

        fun writeAscii(text: String) {
            raw.write(text.toByteArray(StandardCharsets.US_ASCII))
        }

        writeAscii("%PDF-1.4\n")
        // Object 1: Catalog, Object 2: Pages, Object 3: Font (Helvetica)
        // Page objects start at 4: for each page i -> pageObj = 4 + i*2, contentObj = 5 + i*2
        val pageObjIds = pages.indices.map { 4 + it * 2 }

        // Obj 1: Catalog
        offsets += raw.size()
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        // Obj 2: Pages
        offsets += raw.size()
        val kids = pageObjIds.joinToString(" ") { "$it 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>\nendobj\n")

        // Obj 3: Font
        offsets += raw.size()
        writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")

        pages.forEachIndexed { pageIndex, pageLines ->
            currentCoroutineContext().ensureActive()
            val pageObjId = 4 + pageIndex * 2
            val contentObjId = pageObjId + 1
            val contentStream = PerChatExportFormatters.buildPdfPageContentStream(pageLines)
            val contentBytes = contentStream.toByteArray(StandardCharsets.US_ASCII)

            offsets += raw.size()
            writeAscii(
                "$pageObjId 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                    "/Resources << /Font << /F1 3 0 R >> >> /Contents $contentObjId 0 R >>\nendobj\n",
            )

            offsets += raw.size()
            writeAscii("$contentObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
            raw.write(contentBytes)
            writeAscii("\nendstream\nendobj\n")
        }

        val xrefOffset = raw.size()
        writeAscii("xref\n0 ${offsets.size + 1}\n")
        writeAscii("0000000000 65535 f \n")
        for (offset in offsets) {
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
        }
        writeAscii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")

        buffered.write(raw.toByteArray())
        buffered.flush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.PDF)
    }
}

private object PerChatExportFormatters {
    fun buildPdfPageContentStream(pageLines: List<String>): String =
        buildString {
            append("BT\n/F1 10 Tf\n14 TL\n48 748 Td\n")
            pageLines.forEachIndexed { index, line ->
                if (index > 0) append("T*\n")
                append("(")
                append(escapePdfText(line))
                append(") Tj\n")
            }
            append("ET")
        }

    fun wrapPdfLines(
        text: String,
        maxCharsPerLine: Int,
    ): List<String> {
        val result = ArrayList<String>()
        for (paragraph in text.replace("\r\n", "\n").split('\n')) {
            if (paragraph.length <= maxCharsPerLine) {
                result += paragraph
                continue
            }
            var cursor = 0
            while (cursor < paragraph.length) {
                val end = (cursor + maxCharsPerLine).coerceAtMost(paragraph.length)
                result += paragraph.substring(cursor, end)
                cursor = end
            }
        }
        return result
    }

    fun escapePdfText(text: String): String =
        buildString(text.length) {
            for (ch in text) {
                when {
                    ch == '\\' -> append("\\\\")
                    ch == '(' -> append("\\(")
                    ch == ')' -> append("\\)")
                    ch.code in 32..126 -> append(ch)
                    else -> append('?')
                }
            }
        }

    fun formatTimestamp(
        epochMs: Long,
        zoneId: ZoneId,
    ): String {
        if (epochMs <= 0L) return "Unknown time"
        return Instant.ofEpochMilli(epochMs).atZone(zoneId).format(EXPORT_TIMESTAMP_FORMATTER)
    }

    fun escapeCsvField(value: String): String {
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    fun escapeJsonString(value: String): String =
        buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else ->
                        if (ch.code < 0x20) {
                            append(String.format(Locale.US, "\\u%04x", ch.code))
                        } else {
                            append(ch)
                        }
                }
            }
        }
}

@Composable
internal fun ChatExportFormatDialog(
    conversationTitle: String,
    messageCount: Int,
    onSelectFormat: (ChatExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val options =
        listOf(
            Triple(
                ChatExportFormat.TXT,
                stringResource(R.string.inbox_export_format_txt_title),
                stringResource(R.string.inbox_export_format_txt_subtitle),
            ),
            Triple(
                ChatExportFormat.CSV,
                stringResource(R.string.inbox_export_format_csv_title),
                stringResource(R.string.inbox_export_format_csv_subtitle),
            ),
            Triple(
                ChatExportFormat.JSON,
                stringResource(R.string.inbox_export_format_json_title),
                stringResource(R.string.inbox_export_format_json_subtitle),
            ),
            Triple(
                ChatExportFormat.PDF,
                stringResource(R.string.inbox_export_format_pdf_title),
                stringResource(R.string.inbox_export_format_pdf_subtitle),
            ),
        )

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        testTag = "chat_export_format_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_export_dialog_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text =
                    pluralStringResource(
                        R.plurals.inbox_export_dialog_subtitle,
                        messageCount,
                        messageCount,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (conversationTitle.isNotBlank()) {
                Text(
                    text = conversationTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                )
            }

            options.forEach { (format, title, subtitle) ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(
                                role = Role.Button,
                                onClick = { onSelectFormat(format) },
                            ).testTag("export_format_option_${format.extension}"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("export_format_cancel_button"),
                ) {
                    Text(stringResource(R.string.inbox_export_cancel_cta))
                }
            }
        }
    }
}
