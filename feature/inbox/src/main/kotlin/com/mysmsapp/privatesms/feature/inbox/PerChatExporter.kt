package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.HtmlTranscriptMessage
import com.mysmsapp.privatesms.core.common.HtmlTranscriptWriter
import com.mysmsapp.privatesms.core.common.PdfTextEncoder
import com.mysmsapp.privatesms.core.common.XmlExportSupport
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangeSelector
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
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
    XML("XML", "xml", "application/xml"),
    HTML("HTML", "html", "text/html"),
}

enum class ChatExportDelivery {
    SAVE_TO_DEVICE,
    SHARE,
}

sealed interface ChatShareResult {
    data class Launched(
        val exportResult: ChatExportResult,
    ) : ChatShareResult

    data object NoMatches : ChatShareResult

    data object NoTargetApp : ChatShareResult

    data object Failed : ChatShareResult
}

enum class ChatExportScope {
    FULL_CONVERSATION,
    LOADED_ONLY,
    ;

    fun filterMessages(
        messages: List<ExportableChatMessage>,
        dateRangeFilter: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
    ): List<ExportableChatMessage> =
        if (dateRangeFilter.isUnfiltered) {
            messages
        } else {
            messages.filter { dateRangeFilter.matches(it.timestampEpochMs) }
        }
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
    val abortedNoMatches: Boolean = false,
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
        dateRangeFilter: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ChatExportResult =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val resolver = context.contentResolver
            val filteredMessages = ChatExportScope.FULL_CONVERSATION.filterMessages(messages, dateRangeFilter)
            if (filteredMessages.isEmpty()) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                return@withContext ChatExportResult(
                    exportedMessageCount = 0,
                    redactedOtpMessageCount = 0,
                    format = format,
                    abortedNoMatches = true,
                )
            }
            val outputStream =
                resolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("Unable to open output stream for export URI")
            try {
                outputStream.use { stream ->
                    exportToStream(
                        conversationTitle = conversationTitle,
                        messages = filteredMessages,
                        format = format,
                        outputStream = stream,
                        dateRangeFilter = dateRangeFilter,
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
        dateRangeFilter: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ChatExportResult =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val filteredMessages = ChatExportScope.FULL_CONVERSATION.filterMessages(messages, dateRangeFilter)
            if (filteredMessages.isEmpty()) {
                return@withContext ChatExportResult(
                    exportedMessageCount = 0,
                    redactedOtpMessageCount = 0,
                    format = format,
                    abortedNoMatches = true,
                )
            }
            when (format) {
                ChatExportFormat.TXT -> streamTxt(conversationTitle, filteredMessages, outputStream, zoneId, exportedAtEpochMs)
                ChatExportFormat.CSV -> streamCsv(filteredMessages, outputStream, zoneId)
                ChatExportFormat.JSON -> streamJson(conversationTitle, filteredMessages, outputStream, zoneId, exportedAtEpochMs)
                ChatExportFormat.PDF -> streamPdf(conversationTitle, filteredMessages, outputStream, zoneId, exportedAtEpochMs)
                ChatExportFormat.XML -> streamXml(conversationTitle, filteredMessages, outputStream, exportedAtEpochMs)
                ChatExportFormat.HTML ->
                    streamHtml(
                        conversationTitle = conversationTitle,
                        messages = filteredMessages,
                        outputStream = outputStream,
                        dateRangeFilter = dateRangeFilter,
                        zoneId = zoneId,
                        exportedAtEpochMs = exportedAtEpochMs,
                    )
            }
        }

    /**
     * Stages an OTP-redacted transcript in app-private cache under an opaque `FileProvider` slot,
     * schedules automatic orphan cleanup, and launches an `Intent.ACTION_SEND` chooser with
     * `FLAG_GRANT_READ_URI_PERMISSION` and `ClipData`.
     */
    @Suppress("LongParameterList")
    suspend fun shareTranscript(
        context: Context,
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        format: ChatExportFormat,
        dateRangeFilter: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
        stagingStore: MmsPduStagingStore = MmsPduStagingStore(context),
        pruneScheduler: MmsStagedFilePruneScheduler = WorkManagerMmsStagedFilePruneScheduler(context),
        zoneId: ZoneId = ZoneId.systemDefault(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        activityStarter: (Intent) -> Unit = { intent -> context.startActivity(intent) },
    ): ChatShareResult {
        val filteredMessages =
            withContext(ioDispatcher) {
                currentCoroutineContext().ensureActive()
                ChatExportScope.FULL_CONVERSATION.filterMessages(messages, dateRangeFilter)
            }
        if (filteredMessages.isEmpty()) {
            return ChatShareResult.NoMatches
        }
        var exportResult: ChatExportResult? = null
        val stagedSlot =
            try {
                withContext(ioDispatcher) {
                    currentCoroutineContext().ensureActive()
                    val slot =
                        stagingStore.stageTranscriptExport(mimeType = format.mimeType) { out ->
                            exportResult =
                                exportToStream(
                                    conversationTitle = conversationTitle,
                                    messages = filteredMessages,
                                    format = format,
                                    outputStream = out,
                                    dateRangeFilter = dateRangeFilter,
                                    zoneId = zoneId,
                                    exportedAtEpochMs = exportedAtEpochMs,
                                    ioDispatcher = ioDispatcher,
                                )
                        }
                    runCatching { pruneScheduler.scheduleOrphanPrune() }
                    slot
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: IOException) {
                return ChatShareResult.Failed
            } catch (_: SecurityException) {
                return ChatShareResult.Failed
            } catch (_: IllegalArgumentException) {
                return ChatShareResult.Failed
            }

        val resolvedResult = exportResult ?: return ChatShareResult.Failed
        if (resolvedResult.abortedNoMatches || resolvedResult.exportedMessageCount == 0) {
            return ChatShareResult.NoMatches
        }
        return launchTranscriptShareIntent(
            context = context,
            contentUri = stagedSlot.contentUri,
            format = format,
            exportResult = resolvedResult,
            mainDispatcher = mainDispatcher,
            activityStarter = activityStarter,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun launchTranscriptShareIntent(
        context: Context,
        contentUri: Uri,
        format: ChatExportFormat,
        exportResult: ChatExportResult,
        mainDispatcher: CoroutineDispatcher,
        activityStarter: (Intent) -> Unit,
    ): ChatShareResult {
        val shareIntent =
            buildChatTranscriptShareIntent(
                context = context,
                contentUri = contentUri,
                format = format,
            )
        return withContext(mainDispatcher) {
            try {
                activityStarter(shareIntent)
                ChatShareResult.Launched(exportResult)
            } catch (_: ActivityNotFoundException) {
                ChatShareResult.NoTargetApp
            } catch (_: SecurityException) {
                ChatShareResult.Failed
            }
        }
    }

    private suspend fun streamTxt(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val writer = outputStream.bufferedWriter(Charsets.UTF_8)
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
        val writer = outputStream.bufferedWriter(Charsets.UTF_8)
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
                CsvSanitizer.escapeCsvRow(
                    message.timestampEpochMs.toString(),
                    isoTs,
                    message.direction,
                    message.sender,
                    message.category,
                    safeBody,
                ),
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
        val writer = outputStream.bufferedWriter(Charsets.UTF_8)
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
     * Streams a valid multi-page PDF 1.4 document with Helvetica Type1 text in a single pass
     * directly to a byte-counting [BufferedOutputStream] without buffering the full document.
     */
    private suspend fun streamPdf(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val pdfWriter = StreamingPdfWriter(BufferedOutputStream(outputStream))
        pdfWriter.writeHeaderAndFont()

        val pageBuffer = ArrayList<String>(PDF_LINES_PER_PAGE)

        suspend fun appendWrappedLine(line: String) {
            pageBuffer += line
            if (pageBuffer.size >= PDF_LINES_PER_PAGE) {
                currentCoroutineContext().ensureActive()
                pdfWriter.writePage(pageBuffer)
                pageBuffer.clear()
            }
        }

        appendWrappedLine("Conversation: $conversationTitle")
        appendWrappedLine(
            "Exported: ${PerChatExportFormatters.formatTimestamp(exportedAtEpochMs, zoneId)} | Messages: ${messages.size}",
        )
        appendWrappedLine("Note: One-time passwords (OTPs) are redacted for security.")
        appendWrappedLine("----------------------------------------------------------------")

        var redactedCount = 0
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val ts = PerChatExportFormatters.formatTimestamp(message.timestampEpochMs, zoneId)
            val entryText = "[$ts] ${message.sender}: $safeBody"
            for (wrappedLine in PdfTextEncoder.wrapLines(entryText, maxCharsPerLine = PDF_MAX_CHARS_PER_LINE)) {
                appendWrappedLine(wrappedLine)
            }
        }

        if (pageBuffer.isNotEmpty() || pdfWriter.pageCount == 0) {
            currentCoroutineContext().ensureActive()
            pdfWriter.writePage(pageBuffer.ifEmpty { listOf("") })
            pageBuffer.clear()
        }

        pdfWriter.finishAndFlush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.PDF)
    }

    private suspend fun streamXml(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val bufferedOut = BufferedOutputStream(outputStream, XML_STREAM_BUFFER_BYTES)
        val serializer = XmlExportSupport.createXmlSerializer()
        serializer.setOutput(bufferedOut, Charsets.UTF_8.name())
        serializer.startDocument(Charsets.UTF_8.name(), true)
        serializer.text("\n")
        serializer.startTag(null, "smses")
        serializer.attribute(null, "count", messages.size.toString())
        serializer.attribute(null, "backup_date", exportedAtEpochMs.toString())
        serializer.attribute(null, "generator", "MySMSApp")
        serializer.text("\n")

        var redactedCount = 0
        val fallbackAddress = conversationTitle.trim().ifEmpty { "Unknown" }
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val isOutbound = message.direction.equals("OUTBOUND", ignoreCase = true)
            val address =
                if (isOutbound) {
                    fallbackAddress
                } else {
                    message.sender.trim().ifEmpty { fallbackAddress }
                }
            val smsType = if (isOutbound) "2" else "1"
            serializer.text("  ")
            serializer.startTag(null, "sms")
            serializer.attribute(null, "protocol", "0")
            serializer.attribute(null, "address", XmlExportSupport.sanitizeXmlText(address))
            serializer.attribute(null, "date", message.timestampEpochMs.toString())
            serializer.attribute(null, "type", smsType)
            serializer.attribute(null, "read", "1")
            serializer.attribute(null, "status", "-1")
            serializer.attribute(null, "locked", "0")
            serializer.attribute(null, "body", XmlExportSupport.sanitizeXmlText(safeBody))
            serializer.endTag(null, "sms")
            serializer.text("\n")
        }

        serializer.endTag(null, "smses")
        serializer.text("\n")
        serializer.endDocument()
        serializer.flush()
        bufferedOut.flush()
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.XML)
    }

    @Suppress("LongParameterList")
    private suspend fun streamHtml(
        conversationTitle: String,
        messages: List<ExportableChatMessage>,
        outputStream: OutputStream,
        dateRangeFilter: ExportDateRangeFilter,
        zoneId: ZoneId,
        exportedAtEpochMs: Long,
    ): ChatExportResult {
        val htmlWriter = HtmlTranscriptWriter(outputStream)
        val exportedDate = PerChatExportFormatters.formatTimestamp(exportedAtEpochMs, zoneId)
        htmlWriter.writeHeader(
            title = conversationTitle.ifBlank { "Conversation" },
            exportedAtLabel = exportedDate,
            dateRangeLabel = dateRangeFilter.formatSummaryLabel(zoneId = zoneId),
        )
        var redactedCount = 0
        for (message in messages) {
            currentCoroutineContext().ensureActive()
            val (safeBody, didRedact) = redactOtpForExport(message.body, message.isOtpLabeled)
            if (didRedact) redactedCount += 1
            val ts = PerChatExportFormatters.formatTimestamp(message.timestampEpochMs, zoneId)
            val isOutbound = message.direction.equals("OUTBOUND", ignoreCase = true)
            htmlWriter.writeMessage(
                HtmlTranscriptMessage(
                    sender = message.sender,
                    timestampLabel = ts,
                    direction = message.direction,
                    category = message.category,
                    body = safeBody,
                    isOutgoing = isOutbound,
                ),
            )
        }
        htmlWriter.writeFooter(messages.size)
        return ChatExportResult(messages.size, redactedCount, ChatExportFormat.HTML)
    }
}

internal fun buildChatTranscriptShareIntent(
    context: Context,
    contentUri: Uri,
    format: ChatExportFormat,
): Intent {
    val sendIntent =
        Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            clipData = ClipData.newRawUri("transcript.${format.extension}", contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    val chooserTitle = context.getString(R.string.inbox_export_share_chooser_title)
    return Intent.createChooser(sendIntent, chooserTitle).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

private const val XML_STREAM_BUFFER_BYTES = 16 * 1024
private const val PDF_LINES_PER_PAGE = 48
private const val PDF_MAX_CHARS_PER_LINE = 84

/**
 * Single-pass PDF 1.4 writer that streams Page/Content objects directly to a byte-counting
 * [BufferedOutputStream] and emits `/Pages` (obj 2), `/Catalog` (obj 1), `xref`, and `trailer`
 * at the end without holding the full document in memory.
 */
private class StreamingPdfWriter(
    bufferedOutput: BufferedOutputStream,
) {
    private val countingOut = CountingOutputStream(bufferedOutput, closeDelegate = false)
    private val pageObjIds = ArrayList<Int>()
    private val pageAndContentOffsets = ArrayList<Long>()
    private var fontObjOffset: Long = 0L
    private var pagesObjOffset: Long = 0L
    private var catalogObjOffset: Long = 0L

    val pageCount: Int
        get() = pageObjIds.size

    fun writeHeaderAndFont() {
        writeAscii("%PDF-1.4\n")
        // Object 1: Catalog (emitted at end), Object 2: Pages (emitted at end), Object 3: Font
        fontObjOffset = countingOut.bytesWritten
        writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")
    }

    fun writePage(pageLines: List<String>) {
        val pageObjId = 4 + pageObjIds.size * 2
        val contentObjId = pageObjId + 1
        pageObjIds += pageObjId

        val contentBytes = PerChatExportFormatters.buildPdfPageContentStream(pageLines).toByteArray(Charsets.ISO_8859_1)

        pageAndContentOffsets += countingOut.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 3 0 R >> >> /Contents $contentObjId 0 R >>\nendobj\n",
        )

        pageAndContentOffsets += countingOut.bytesWritten
        writeAscii("$contentObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
        countingOut.write(contentBytes)
        writeAscii("\nendstream\nendobj\n")
    }

    fun finishAndFlush() {
        pagesObjOffset = countingOut.bytesWritten
        val kids = pageObjIds.joinToString(" ") { "$it 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pageObjIds.size} >>\nendobj\n")

        catalogObjOffset = countingOut.bytesWritten
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        val totalObjects = 3 + pageAndContentOffsets.size
        val xrefOffset = countingOut.bytesWritten
        writeAscii("xref\n0 ${totalObjects + 1}\n")
        writeAscii("0000000000 65535 f \n")
        writeXrefEntry(catalogObjOffset)
        writeXrefEntry(pagesObjOffset)
        writeXrefEntry(fontObjOffset)
        for (offset in pageAndContentOffsets) {
            writeXrefEntry(offset)
        }
        writeAscii("trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        countingOut.flush()
    }

    private fun writeXrefEntry(offset: Long) {
        writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
    }

    private fun writeAscii(text: String) {
        countingOut.write(text.toByteArray(Charsets.US_ASCII))
    }
}

private object PerChatExportFormatters {
    fun buildPdfPageContentStream(pageLines: List<String>): String =
        buildString {
            append("BT\n/F1 10 Tf\n14 TL\n48 748 Td\n")
            pageLines.forEachIndexed { index, line ->
                if (index > 0) append("T*\n")
                append("(")
                append(PdfTextEncoder.encodeWinAnsiPdfLiteral(line))
                append(") Tj\n")
            }
            append("ET")
        }

    fun formatTimestamp(
        epochMs: Long,
        zoneId: ZoneId,
    ): String {
        if (epochMs <= 0L) return "Unknown time"
        return Instant.ofEpochMilli(epochMs).atZone(zoneId).format(EXPORT_TIMESTAMP_FORMATTER)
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

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun ChatExportFormatDialog(
    conversationTitle: String,
    messageCount: Int,
    onSelectFormat: (ChatExportFormat) -> Unit,
    onDismiss: () -> Unit,
    selectedFormat: ChatExportFormat = ChatExportFormat.TXT,
    onConfirmExport: () -> Unit = {},
    hasMoreOlderMessages: Boolean = false,
    selectedScope: ChatExportScope =
        if (hasMoreOlderMessages) ChatExportScope.FULL_CONVERSATION else ChatExportScope.LOADED_ONLY,
    onSelectScope: (ChatExportScope) -> Unit = {},
    allowShare: Boolean = true,
    selectedDelivery: ChatExportDelivery = ChatExportDelivery.SAVE_TO_DEVICE,
    onSelectDelivery: (ChatExportDelivery) -> Unit = {},
    selectedDateRange: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
    onSelectDateRange: (ExportDateRangeFilter) -> Unit = {},
    matchedMessageCount: Int? = null,
    isCountingMatches: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val effectiveDelivery = if (allowShare) selectedDelivery else ChatExportDelivery.SAVE_TO_DEVICE
    val canConfirmExport = !isCountingMatches && (matchedMessageCount == null || matchedMessageCount > 0)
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
            Triple(
                ChatExportFormat.XML,
                stringResource(R.string.inbox_export_format_xml_title),
                stringResource(R.string.inbox_export_format_xml_subtitle),
            ),
            Triple(
                ChatExportFormat.HTML,
                stringResource(R.string.inbox_export_format_html_title),
                stringResource(R.string.inbox_export_format_html_subtitle),
            ),
        )
    val confirmCtaLabel =
        if (effectiveDelivery == ChatExportDelivery.SHARE) {
            stringResource(R.string.inbox_export_confirm_share_cta, selectedFormat.displayName)
        } else {
            stringResource(R.string.inbox_export_confirm_save_cta, selectedFormat.displayName)
        }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "chat_export_format_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
        ) {
            // Sticky Header
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(
                        title = stringResource(R.string.inbox_export_dialog_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (conversationTitle.isNotBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = colors.secondaryContainer,
                        ) {
                            Text(
                                text = conversationTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    text =
                        if (hasMoreOlderMessages) {
                            stringResource(R.string.inbox_export_dialog_subtitle_full_history)
                        } else {
                            pluralStringResource(
                                R.plurals.inbox_export_dialog_subtitle,
                                messageCount,
                                messageCount,
                            )
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }

            // Scrollable Grouped Controls
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hasMoreOlderMessages) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.inbox_export_section_scope),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.testTag("export_section_header_scope"),
                        )
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectableGroup()
                                    .testTag("export_scope_group"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val fullSelected = selectedScope == ChatExportScope.FULL_CONVERSATION
                            val loadedSelected = selectedScope == ChatExportScope.LOADED_ONLY
                            ChatExportSegmentedOption(
                                label = stringResource(R.string.inbox_export_scope_full_title),
                                selected = fullSelected,
                                leadingIcon = if (fullSelected) Icons.Filled.Check else null,
                                testTag = "export_scope_full",
                                onClick = { onSelectScope(ChatExportScope.FULL_CONVERSATION) },
                                modifier = Modifier.weight(1f),
                            )
                            ChatExportSegmentedOption(
                                label = stringResource(R.string.inbox_export_scope_loaded_title, messageCount),
                                selected = loadedSelected,
                                leadingIcon = if (loadedSelected) Icons.Filled.Check else null,
                                testTag = "export_scope_loaded",
                                onClick = { onSelectScope(ChatExportScope.LOADED_ONLY) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SectionHeader(
                        title = stringResource(R.string.inbox_export_section_delivery),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("export_section_header_delivery"),
                    )
                    if (allowShare) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectableGroup()
                                    .testTag("export_delivery_group"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ChatExportSegmentedOption(
                                label = stringResource(R.string.inbox_export_delivery_save_title),
                                selected = effectiveDelivery == ChatExportDelivery.SAVE_TO_DEVICE,
                                leadingIcon = Icons.Outlined.Folder,
                                testTag = "export_delivery_save",
                                onClick = { onSelectDelivery(ChatExportDelivery.SAVE_TO_DEVICE) },
                                modifier = Modifier.weight(1f),
                            )
                            ChatExportSegmentedOption(
                                label = stringResource(R.string.inbox_export_delivery_share_title),
                                selected = effectiveDelivery == ChatExportDelivery.SHARE,
                                leadingIcon = Icons.Outlined.Share,
                                testTag = "export_delivery_share",
                                onClick = { onSelectDelivery(ChatExportDelivery.SHARE) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            text =
                                if (effectiveDelivery == ChatExportDelivery.SHARE) {
                                    stringResource(R.string.inbox_export_delivery_share_subtitle)
                                } else {
                                    stringResource(R.string.inbox_export_delivery_save_subtitle)
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.testTag("export_delivery_caption"),
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.inbox_export_vault_share_disabled_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.testTag("export_vault_share_disabled_notice"),
                        )
                    }
                }

                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SectionHeader(
                        title = stringResource(R.string.inbox_export_section_format),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("export_section_header_format"),
                    )
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectableGroup()
                                .testTag("export_format_group"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        options.forEach { (format, title, subtitle) ->
                            ChatExportFormatOptionRow(
                                title = title,
                                subtitle = subtitle,
                                selected = selectedFormat == format,
                                testTag = "export_format_option_${format.extension}",
                                onClick = { onSelectFormat(format) },
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))

                ExportDateRangeSelector(
                    selectedFilter = selectedDateRange,
                    onFilterChange = onSelectDateRange,
                    title = stringResource(R.string.inbox_export_section_date_range),
                    showHeadingSemantics = true,
                )
            }

            // Sticky Footer
            ChatExportDialogFooter(
                matchedMessageCount = matchedMessageCount,
                isCountingMatches = isCountingMatches,
                canConfirmExport = canConfirmExport,
                confirmCtaLabel = confirmCtaLabel,
                onDismiss = onDismiss,
                onConfirmExport = onConfirmExport,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ChatExportDialogFooter(
    matchedMessageCount: Int?,
    isCountingMatches: Boolean,
    canConfirmExport: Boolean,
    confirmCtaLabel: String,
    onDismiss: () -> Unit,
    onConfirmExport: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (isCountingMatches || matchedMessageCount != null) {
        ChatExportMatchCountBanner(
            matchedMessageCount = matchedMessageCount,
            isCountingMatches = isCountingMatches,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        )
    }
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
    AdaptiveActionRow(
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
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
        Button(
            onClick = onConfirmExport,
            enabled = canConfirmExport,
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("export_format_confirm_button"),
        ) {
            Text(confirmCtaLabel)
        }
    }
}

@Composable
private fun ChatExportMatchCountBanner(
    matchedMessageCount: Int?,
    isCountingMatches: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    when {
        isCountingMatches -> {
            val countingText = stringResource(R.string.inbox_export_counting_matches)
            Row(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("export_match_count_loading"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccessibleProgressIndicator(
                    contentDescription = countingText,
                    variant = AccessibleProgressIndicatorVariant.Circular,
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = countingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        matchedMessageCount == 0 -> {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = colors.errorContainer,
                modifier =
                    modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("export_zero_match_notice"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = colors.onErrorContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.inbox_export_zero_match_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onErrorContainer,
                    )
                }
            }
        }

        matchedMessageCount != null -> {
            Text(
                text =
                    pluralStringResource(
                        R.plurals.inbox_export_match_count_preview,
                        matchedMessageCount,
                        matchedMessageCount,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("export_match_count_preview"),
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ChatExportSegmentedOption(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector?,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val contentColor = if (selected) colors.primary else colors.onSurfaceVariant
    Surface(
        shape = CircleShape,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, if (selected) colors.primary else extended.controlBorder),
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {}
                .testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ChatExportFormatOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer.copy(alpha = 0.7f) else Color.Transparent,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).semantics(mergeDescendants = true) {}
                .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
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
            RadioButton(
                selected = selected,
                onClick = null,
            )
        }
    }
}
