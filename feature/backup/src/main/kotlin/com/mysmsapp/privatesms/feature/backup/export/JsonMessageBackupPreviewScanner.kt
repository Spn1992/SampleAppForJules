package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummaryAccumulator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Pass 1 streaming preview scanner for JSON message backups.
 *
 * Auto-detects both Fossify Messages JSON arrays (`SmsBackup` / `MmsBackup`) and this app's
 * `mysmsapp_plaintext_v1` JSON object wrapper, collecting bounded per-conversation summaries,
 * date bounds, and SMS/MMS/attachment counts without writing records or decoding large base64
 * binary payloads into RAM.
 */
internal object JsonMessageBackupPreviewScanner {
    suspend fun scanPreview(inputStream: InputStream): RestoreArchivePreview {
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        val accumulator = RestoreConversationSummaryAccumulator()
        val counters = ScanCounters()

        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> scanFossifyArray(reader, accumulator, counters)
            JsonToken.BEGIN_OBJECT -> scanPlaintextObject(reader, accumulator, counters)
            else -> throw IOException("Unsupported JSON backup root element. Expected array or object.")
        }

        return RestoreArchivePreview(
            smsCount = counters.smsCount,
            mmsCount = counters.mmsCount,
            attachmentCount = counters.attachmentCount,
            conversations = accumulator.buildSummaries(),
            earliestTimestampEpochMs = accumulator.earliestTimestampEpochMs,
            latestTimestampEpochMs = accumulator.latestTimestampEpochMs,
        )
    }

    private class ScanCounters {
        var smsCount: Int = 0
        var mmsCount: Int = 0
        var attachmentCount: Int = 0
    }

    private class FossifyRecordPreviewState {
        var explicitKind: String? = null
        var hasMmsFields: Boolean = false
        var address: String? = null
        var body: String? = null
        var rawDate: Long? = null
        var messageBox: Int? = null
        var subject: String? = null
        val addresses = mutableListOf<Pair<Int, String>>()
        var textSnippet: String? = null
        var hasAnyPart: Boolean = false
        var binaryPartCount: Int = 0

        fun recordPart(
            contentType: String,
            text: String?,
            hasBinaryData: Boolean,
        ) {
            if (contentType.isEmpty() || contentType.equals("application/smil", ignoreCase = true)) return
            hasAnyPart = true
            val isPlainText = contentType.startsWith("text/plain", ignoreCase = true)
            if (hasBinaryData && !(isPlainText && !text.isNullOrBlank())) {
                binaryPartCount++
            } else if (textSnippet == null && isPlainText && !text.isNullOrBlank()) {
                textSnippet = RestoreConversationKeyNormalizer.truncateSnippet(text)
            }
        }
    }

    private suspend fun scanFossifyArray(
        reader: JsonReader,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val state = readFossifyPreviewRecord(reader)
            if (isFossifyMmsRecord(state.explicitKind, state.hasMmsFields)) {
                recordFossifyMmsPreview(state, accumulator, counters)
            } else {
                recordFossifySmsPreview(state, accumulator, counters)
            }
        }
        reader.endArray()
    }

    @Suppress("CyclomaticComplexMethod")
    private fun readFossifyPreviewRecord(reader: JsonReader): FossifyRecordPreviewState {
        val state = FossifyRecordPreviewState()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "backup_type", "backupType" -> state.explicitKind = JsonBackupFieldReader.readNullableString(reader)
                "type" -> {
                    val rawType = JsonBackupFieldReader.readNullableString(reader)
                    if (rawType != null && rawType.trim().toIntOrNull() == null) {
                        state.explicitKind = rawType
                    }
                }
                "address" -> state.address = JsonBackupFieldReader.readNullableString(reader)
                "body" -> state.body = JsonBackupFieldReader.readNullableString(reader)
                "date" -> state.rawDate = JsonBackupFieldReader.readNullableLong(reader)
                "msg_box", "messageBox" -> {
                    state.hasMmsFields = true
                    state.messageBox = JsonBackupFieldReader.readNullableInt(reader)
                }
                "sub", "subject" -> {
                    state.subject = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                }
                "addresses" -> {
                    state.hasMmsFields = true
                    readFossifyAddressesPreview(reader, state)
                }
                "parts" -> {
                    state.hasMmsFields = true
                    readFossifyPartsPreview(reader, state)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return state
    }

    private fun readFossifyAddressesPreview(
        reader: JsonReader,
        state: FossifyRecordPreviewState,
    ) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var addr = ""
            var addrType = MmsAddressRole.TYPE_FROM
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "address" -> addr = JsonBackupFieldReader.readNullableString(reader)?.trim().orEmpty()
                    "type" -> addrType = JsonBackupFieldReader.readNullableInt(reader) ?: MmsAddressRole.TYPE_FROM
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                state.addresses += addrType to addr
            }
        }
        reader.endArray()
    }

    private fun readFossifyPartsPreview(
        reader: JsonReader,
        state: FossifyRecordPreviewState,
    ) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            scanSingleMmsPartPreview(reader, state)
        }
        reader.endArray()
    }

    private fun scanSingleMmsPartPreview(
        reader: JsonReader,
        state: FossifyRecordPreviewState,
    ) {
        var contentType = ""
        var text: String? = null
        var hasBinaryData = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "ct", "contentType", "content_type" -> contentType = JsonBackupFieldReader.readNullableString(reader)?.trim().orEmpty()
                "text" -> text = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it != "null" }
                "data" -> {
                    // Never allocate large base64 payloads into RAM during Pass 1 preview scanning.
                    if (reader.peek() == JsonToken.STRING) {
                        hasBinaryData = true
                    }
                    reader.skipValue()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        state.recordPart(contentType, text, hasBinaryData)
    }

    private fun recordFossifyMmsPreview(
        state: FossifyRecordPreviewState,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        val timestampMs = state.rawDate?.let(::normalizeBackupMmsTimestamp) ?: return
        if (timestampMs <= 0L || (state.addresses.isEmpty() && !state.hasAnyPart)) return
        val msgBox = state.messageBox?.takeIf { it > 0 } ?: Telephony.Mms.MESSAGE_BOX_INBOX
        accumulator.recordMessage(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(msgBox, state.addresses),
            displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(msgBox, state.addresses),
            timestampEpochMs = timestampMs,
            rawSnippet = state.textSnippet ?: state.subject,
        )
        counters.mmsCount++
        counters.attachmentCount += state.binaryPartCount
    }

    private fun recordFossifySmsPreview(
        state: FossifyRecordPreviewState,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        val address = state.address?.trim().orEmpty()
        val timestampMs = state.rawDate ?: return
        if (address.isEmpty() || timestampMs <= 0L) return
        accumulator.recordMessage(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(address),
            displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address),
            timestampEpochMs = timestampMs,
            rawSnippet = state.body,
        )
        counters.smsCount++
    }

    private suspend fun scanPlaintextObject(
        reader: JsonReader,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        var format: String? = null
        var sawMessages = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "format" -> {
                    format = JsonBackupFieldReader.readNullableString(reader)
                    if (format != null && format != PLAINTEXT_JSON_FORMAT_V1) {
                        throw IOException("Unsupported JSON backup format: $format")
                    }
                }
                "messages" -> {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw IOException("JSON backup 'messages' field must be an array.")
                    }
                    sawMessages = true
                    scanPlaintextMessagesArray(reader, accumulator, counters)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!sawMessages) {
            throw IOException("JSON backup is missing 'messages' array.")
        }
    }

    private suspend fun scanPlaintextMessagesArray(
        reader: JsonReader,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var sender = ""
            var timestampEpochMs: Long? = null
            var timestampIso: String? = null
            var body: String? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "sender", "address" -> sender = JsonBackupFieldReader.readNullableString(reader)?.trim().orEmpty()
                    "timestampEpochMs" -> timestampEpochMs = JsonBackupFieldReader.readNullableLong(reader)
                    "timestampIso" -> timestampIso = JsonBackupFieldReader.readNullableString(reader)
                    "body" -> body = JsonBackupFieldReader.readNullableString(reader)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            val resolvedTimestamp =
                timestampEpochMs?.takeIf { it > 0L } ?: JsonBackupFieldReader.parseIsoTimestampEpochMs(timestampIso)
            if (sender.isNotEmpty() && resolvedTimestamp != null && resolvedTimestamp > 0L) {
                accumulator.recordMessage(
                    conversationKey = RestoreConversationKeyNormalizer.smsKey(sender),
                    displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(sender),
                    timestampEpochMs = resolvedTimestamp,
                    rawSnippet = body,
                )
                counters.smsCount++
            }
        }
        reader.endArray()
    }
}
