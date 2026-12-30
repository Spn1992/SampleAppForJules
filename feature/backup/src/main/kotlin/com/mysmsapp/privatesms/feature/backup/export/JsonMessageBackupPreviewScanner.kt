package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream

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
        val reader = JsonReader(inputStream.reader(Charsets.UTF_8))
        val previewBuilder = BackupPreviewScanBuilder()

        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> scanFossifyArray(reader, previewBuilder)
            JsonToken.BEGIN_OBJECT ->
                JsonBackupFieldReader.readPlaintextMessagesEnvelope(reader) {
                    scanPlaintextMessagesArray(reader, previewBuilder)
                }
            else -> throw IOException("Unsupported JSON backup root element. Expected array or object.")
        }

        return previewBuilder.build()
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
        val parts = BackupPreviewMmsPartAccumulator()

        fun recordPart(
            contentType: String,
            text: String?,
            hasBinaryData: Boolean,
        ) {
            parts.recordPart(contentType = contentType, text = text, hasBinaryData = hasBinaryData)
        }
    }

    private suspend fun scanFossifyArray(
        reader: JsonReader,
        previewBuilder: BackupPreviewScanBuilder,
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
                recordFossifyMmsPreview(state, previewBuilder)
            } else {
                recordFossifySmsPreview(state, previewBuilder)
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
                    JsonBackupFieldReader.forEachFossifyAddress(reader) { addrType, addr ->
                        state.addresses += addrType to addr
                    }
                }
                "parts" -> {
                    state.hasMmsFields = true
                    JsonBackupFieldReader.forEachJsonObjectInArray(reader) {
                        scanSingleMmsPartPreview(reader, state)
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return state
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
        previewBuilder: BackupPreviewScanBuilder,
    ) {
        val timestampMs = state.rawDate?.let(::normalizeBackupMmsTimestamp) ?: return
        if (timestampMs <= 0L || (state.addresses.isEmpty() && !state.parts.hasAnyPart)) return
        val msgBox = state.messageBox?.takeIf { it > 0 } ?: Telephony.Mms.MESSAGE_BOX_INBOX
        previewBuilder.recordMms(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(msgBox, state.addresses),
            displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(msgBox, state.addresses),
            timestampEpochMs = timestampMs,
            rawSnippet = state.parts.textSnippet ?: state.subject,
            binaryPartCount = state.parts.binaryPartCount,
        )
    }

    private fun recordFossifySmsPreview(
        state: FossifyRecordPreviewState,
        previewBuilder: BackupPreviewScanBuilder,
    ) {
        val address = state.address?.trim().orEmpty()
        val timestampMs = state.rawDate ?: return
        if (address.isEmpty() || timestampMs <= 0L) return
        previewBuilder.recordSms(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(address),
            displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address),
            timestampEpochMs = timestampMs,
            rawSnippet = state.body,
        )
    }

    private suspend fun scanPlaintextMessagesArray(
        reader: JsonReader,
        previewBuilder: BackupPreviewScanBuilder,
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
                previewBuilder.recordSms(
                    conversationKey = RestoreConversationKeyNormalizer.smsKey(sender),
                    displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(sender),
                    timestampEpochMs = resolvedTimestamp,
                    rawSnippet = body,
                )
            }
        }
        reader.endArray()
    }
}
