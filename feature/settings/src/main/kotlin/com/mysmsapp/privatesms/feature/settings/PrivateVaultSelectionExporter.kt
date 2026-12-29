package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER = "[REDACTED OTP]"
private val VAULT_EXPORT_UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9._-]+")
private val VAULT_EXPORT_MULTI_UNDERSCORE_REGEX = Regex("_+")
private val VAULT_EXPORT_TXT_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
private const val MAX_OTP_REDACTION_PASSES = 10

enum class VaultSelectionExportFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
) {
    TXT("TXT", "txt", "text/plain"),
    JSON("JSON", "json", "application/json"),
}

internal data class VaultCreateExportDocumentRequest(
    val format: VaultSelectionExportFormat,
    val fileName: String,
)

/**
 * Storage Access Framework contract delegating to [ActivityResultContracts.CreateDocument]
 * with the exact MIME type for the chosen [VaultSelectionExportFormat].
 */
internal class CreateVaultExportDocumentContract : ActivityResultContract<VaultCreateExportDocumentRequest, Uri?>() {
    override fun createIntent(
        context: Context,
        input: VaultCreateExportDocumentRequest,
    ): Intent = ActivityResultContracts.CreateDocument(input.format.mimeType).createIntent(context, input.fileName)

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

internal data class VaultSelectionExportResult(
    val exportedMessageCount: Int,
    val redactedOtpMessageCount: Int,
    val format: VaultSelectionExportFormat,
)

internal sealed interface VaultSelectionExportOutcome {
    data class Success(
        val result: VaultSelectionExportResult,
    ) : VaultSelectionExportOutcome

    data object AbortedVaultLocked : VaultSelectionExportOutcome

    data object Failed : VaultSelectionExportOutcome
}

internal fun buildSanitizedVaultExportFilename(
    threadTitle: String,
    format: VaultSelectionExportFormat,
    date: LocalDate = LocalDate.now(),
): String {
    val sanitizedTitle =
        threadTitle
            .trim()
            .replace(VAULT_EXPORT_UNSAFE_FILENAME_REGEX, "_")
            .replace(VAULT_EXPORT_MULTI_UNDERSCORE_REGEX, "_")
            .trim('_', '.')
            .take(48)
            .ifEmpty { "private_vault" }
    val dateStr = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
    return "vault_${sanitizedTitle}_$dateStr.${format.extension}"
}

internal fun formatVaultAttachmentPlaceholder(attachment: VaultAttachmentMetadata): String {
    val label =
        attachment.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: attachment.mimeType.trim().ifEmpty { "attachment" }
    val sizeSuffix =
        attachment.byteSize
            ?.takeIf { it > 0L }
            ?.let { bytes -> " ($bytes bytes)" }
            .orEmpty()
    return "[Attachment omitted: $label$sizeSuffix]"
}

/**
 * Redacts all detected OTP verification codes in [raw] using [OtpCodeExtractor], returning
 * the scrubbed text and whether any OTP code was redacted.
 */
internal fun redactVaultOtpCodes(raw: String): Pair<String, Boolean> {
    if (raw.isBlank()) return raw to false
    var current = raw
    var didRedact = false
    repeat(MAX_OTP_REDACTION_PASSES) {
        val extracted = OtpCodeExtractor.extractOtpCode(current) ?: return current to didRedact
        val updated = current.replace(extracted, VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER)
        if (updated == current) return current to didRedact
        current = updated
        didRedact = true
    }
    return current to didRedact
}

internal data class VaultSelectionExportPayload(
    val threadTitle: String,
    val messages: List<PrivateVaultConversationItem>,
    val format: VaultSelectionExportFormat,
    val youLabel: String = "You",
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

/**
 * Streams selected vaulted messages directly to [outputStream] in chronological order as
 * OTP-redacted TXT or JSON with attachment placeholders (zero encrypted binary media bundling
 * and zero plaintext temp files in app cache).
 */
internal fun streamVaultSelectionExportToOutputStream(
    payload: VaultSelectionExportPayload,
    outputStream: OutputStream,
): VaultSelectionExportResult {
    val chronological =
        payload.messages.sortedWith(
            compareBy<PrivateVaultConversationItem> { it.timestampMillis }
                .thenBy { it.meta.messageMetaId },
        )
    var redactedMessageCount = 0

    BufferedWriter(OutputStreamWriter(outputStream, Charsets.UTF_8)).use { writer ->
        redactedMessageCount =
            when (payload.format) {
                VaultSelectionExportFormat.TXT ->
                    VaultSelectionExportWriter.writeTxt(
                        writer = writer,
                        payload = payload,
                        chronological = chronological,
                    )
                VaultSelectionExportFormat.JSON ->
                    VaultSelectionExportWriter.writeJson(
                        writer = writer,
                        payload = payload,
                        chronological = chronological,
                    )
            }
        writer.flush()
    }

    return VaultSelectionExportResult(
        exportedMessageCount = chronological.size,
        redactedOtpMessageCount = redactedMessageCount,
        format = payload.format,
    )
}

/**
 * Re-checks [isVaultUnlocked] before opening [uri] and before writing any bytes so an
 * auto-lock during the SAF picker handoff aborts cleanly with zero bytes written.
 */
internal suspend fun exportVaultSelectionToUri(
    payload: VaultSelectionExportPayload,
    uri: Uri,
    isVaultUnlocked: () -> Boolean,
    openOutputStream: (Uri) -> OutputStream?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): VaultSelectionExportOutcome {
    if (!isVaultUnlocked()) {
        return VaultSelectionExportOutcome.AbortedVaultLocked
    }
    if (payload.messages.isEmpty()) {
        return VaultSelectionExportOutcome.Failed
    }
    return try {
        withContext(ioDispatcher) {
            if (!isVaultUnlocked()) {
                return@withContext VaultSelectionExportOutcome.AbortedVaultLocked
            }
            val outputStream = openOutputStream(uri) ?: return@withContext VaultSelectionExportOutcome.Failed
            outputStream.use { stream ->
                if (!isVaultUnlocked()) {
                    return@withContext VaultSelectionExportOutcome.AbortedVaultLocked
                }
                val result =
                    streamVaultSelectionExportToOutputStream(
                        payload = payload,
                        outputStream = stream,
                    )
                VaultSelectionExportOutcome.Success(result)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (
        @Suppress("TooGenericExceptionCaught") _: Throwable,
    ) {
        VaultSelectionExportOutcome.Failed
    }
}

private object VaultSelectionExportWriter {
    fun writeTxt(
        writer: BufferedWriter,
        payload: VaultSelectionExportPayload,
        chronological: List<PrivateVaultConversationItem>,
    ): Int {
        writer.appendLine("Private Vault Export: ${payload.threadTitle}")
        writer.appendLine("Selected messages: ${chronological.size}")
        writer.appendLine("Notice: Unencrypted export. Detected OTP codes are redacted; MMS media binaries are omitted.")
        writer.appendLine()

        var redactedMessageCount = 0
        chronological.forEachIndexed { index, item ->
            val sender = resolveSenderLabel(item, payload.youLabel)
            val formattedTime =
                Instant
                    .ofEpochMilli(item.timestampMillis)
                    .atZone(payload.zoneId)
                    .format(VAULT_EXPORT_TXT_TIMESTAMP_FORMATTER)
            val (redactedSubject, subjectRedacted) =
                item.subject
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::redactVaultOtpCodes) ?: (null to false)
            val (redactedBody, bodyRedacted) = redactVaultOtpCodes(item.bodyText)
            if (subjectRedacted || bodyRedacted) {
                redactedMessageCount += 1
            }
            writer.appendLine("[$formattedTime] $sender")
            if (!redactedSubject.isNullOrEmpty()) {
                writer.appendLine("Subject: $redactedSubject")
            }
            if (redactedBody.isNotBlank()) {
                writer.appendLine(redactedBody)
            }
            item.attachments.forEach { attachment ->
                writer.appendLine(formatVaultAttachmentPlaceholder(attachment))
            }
            if (index < chronological.lastIndex) {
                writer.appendLine()
            }
        }
        return redactedMessageCount
    }

    fun writeJson(
        writer: BufferedWriter,
        payload: VaultSelectionExportPayload,
        chronological: List<PrivateVaultConversationItem>,
    ): Int {
        var redactedMessageCount = 0
        writer.appendLine("{")
        writer.append("  \"threadTitle\": ").append(escapeJsonString(payload.threadTitle)).appendLine(",")
        writer.append("  \"encrypted\": false,").appendLine()
        writer.append("  \"otpCodesRedacted\": true,").appendLine()
        writer.append("  \"mmsBinaryMediaIncluded\": false,").appendLine()
        writer.append("  \"messageCount\": ").append(chronological.size.toString()).appendLine(",")
        writer.appendLine("  \"messages\": [")

        chronological.forEachIndexed { index, item ->
            if (writeJsonMessage(writer, item, payload, isLast = index == chronological.lastIndex)) {
                redactedMessageCount += 1
            }
        }
        writer.appendLine("  ]")
        writer.appendLine("}")
        return redactedMessageCount
    }

    private fun writeJsonMessage(
        writer: BufferedWriter,
        item: PrivateVaultConversationItem,
        payload: VaultSelectionExportPayload,
        isLast: Boolean,
    ): Boolean {
        val sender = resolveSenderLabel(item, payload.youLabel)
        val isoTimestamp =
            Instant
                .ofEpochMilli(item.timestampMillis)
                .atZone(payload.zoneId)
                .toOffsetDateTime()
                .toString()
        val (redactedSubject, subjectRedacted) =
            item.subject
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::redactVaultOtpCodes) ?: (null to false)
        val (redactedBody, bodyRedacted) = redactVaultOtpCodes(item.bodyText)
        val otpRedacted = subjectRedacted || bodyRedacted

        writer.appendLine("    {")
        writer.append("      \"messageMetaId\": ").append(item.meta.messageMetaId.toString()).appendLine(",")
        writer.append("      \"timestampMillis\": ").append(item.timestampMillis.toString()).appendLine(",")
        writer.append("      \"timestampIso\": ").append(escapeJsonString(isoTimestamp)).appendLine(",")
        writer
            .append("      \"direction\": ")
            .append(escapeJsonString(if (item.isOutbound) "OUTBOUND" else "INBOUND"))
            .appendLine(",")
        writer.append("      \"sender\": ").append(escapeJsonString(sender)).appendLine(",")
        val subjectJson = redactedSubject?.let(::escapeJsonString) ?: "null"
        writer.append("      \"subject\": ").append(subjectJson).appendLine(",")
        writer.append("      \"body\": ").append(escapeJsonString(redactedBody)).appendLine(",")
        writer.append("      \"otpRedacted\": ").append(otpRedacted.toString()).appendLine(",")
        writeJsonAttachments(writer, item.attachments)
        writer.append("    }")
        if (!isLast) {
            writer.append(",")
        }
        writer.appendLine()
        return otpRedacted
    }

    private fun writeJsonAttachments(
        writer: BufferedWriter,
        attachments: List<VaultAttachmentMetadata>,
    ) {
        writer.append("      \"attachments\": [")
        if (attachments.isEmpty()) {
            writer.appendLine("]")
            return
        }
        writer.appendLine()
        attachments.forEachIndexed { idx, attachment ->
            val placeholder = formatVaultAttachmentPlaceholder(attachment)
            val displayNameJson = attachment.displayName?.let(::escapeJsonString) ?: "null"
            writer.append("        {\"displayName\": ").append(displayNameJson)
            writer.append(", \"mimeType\": ").append(escapeJsonString(attachment.mimeType))
            writer.append(", \"byteSize\": ").append(attachment.byteSize?.toString() ?: "null")
            writer.append(", \"binaryOmitted\": true")
            writer.append(", \"placeholder\": ").append(escapeJsonString(placeholder)).append("}")
            if (idx < attachments.lastIndex) {
                writer.append(",")
            }
            writer.appendLine()
        }
        writer.appendLine("      ]")
    }

    private fun resolveSenderLabel(
        item: PrivateVaultConversationItem,
        youLabel: String,
    ): String =
        if (item.isOutbound) {
            youLabel
        } else {
            item.meta.displayTitle
                .ifBlank { item.meta.address }
                .ifBlank { "Unknown" }
        }

    private fun escapeJsonString(value: String): String =
        buildString(value.length + 2) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else ->
                        if (ch.code < 0x20) {
                            append("\\u%04x".format(Locale.US, ch.code))
                        } else {
                            append(ch)
                        }
                }
            }
            append('"')
        }
}

/**
 * `FLAG_SECURE` (`SecureFlagPolicy.SecureOn`) warning dialog shown before launching the Android
 * Storage Access Framework picker to export selected Private Vault messages.
 */
@Composable
internal fun PrivateVaultExportConfirmDialog(
    selectedCount: Int,
    onConfirm: (VaultSelectionExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    var selectedFormat by remember { mutableStateOf(VaultSelectionExportFormat.TXT) }
    val safeCount = maxOf(1, selectedCount)

    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.private_vault_export_dialog_title),
        modifier = Modifier.testTag("private_vault_export_confirm_dialog"),
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        icon = {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            id = R.plurals.private_vault_export_dialog_body,
                            count = safeCount,
                            safeCount,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = stringResource(R.string.private_vault_export_format_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .semantics { heading() }
                            .testTag("vault_export_format_heading"),
                )

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    VaultExportFormatOptionRow(
                        label = stringResource(R.string.private_vault_export_format_txt_label),
                        subtitle = stringResource(R.string.private_vault_export_format_txt_subtitle),
                        selected = selectedFormat == VaultSelectionExportFormat.TXT,
                        onSelect = { selectedFormat = VaultSelectionExportFormat.TXT },
                        testTag = "vault_export_format_txt",
                    )
                    VaultExportFormatOptionRow(
                        label = stringResource(R.string.private_vault_export_format_json_label),
                        subtitle = stringResource(R.string.private_vault_export_format_json_subtitle),
                        selected = selectedFormat == VaultSelectionExportFormat.JSON,
                        onSelect = { selectedFormat = VaultSelectionExportFormat.JSON },
                        testTag = "vault_export_format_json",
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedFormat) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("vault_export_confirm_btn"),
            ) {
                Text(text = stringResource(R.string.private_vault_export_confirm_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("vault_export_cancel_btn"),
            ) {
                Text(text = stringResource(R.string.private_vault_export_cancel_cta))
            }
        },
    )
}

@Composable
private fun VaultExportFormatOptionRow(
    label: String,
    subtitle: String,
    selected: Boolean,
    onSelect: () -> Unit,
    testTag: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    onClick = onSelect,
                    role = Role.RadioButton,
                ).padding(vertical = 4.dp)
                .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
