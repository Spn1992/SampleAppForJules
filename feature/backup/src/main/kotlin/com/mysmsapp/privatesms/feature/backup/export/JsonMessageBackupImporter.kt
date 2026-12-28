package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Streaming pull-based (`android.util.JsonReader`) importer for JSON message backups.
 *
 * Auto-detects and imports both:
 * - Fossify Messages JSON arrays (`SmsBackup` and `MmsBackup` objects, including MMS address roles
 *   and base64 attachments)
 * - This app's `mysmsapp_plaintext_v1` JSON exports ([PlaintextMessageExporter])
 *
 * Decodes base64 binary MMS parts in bounded memory (spilling payloads larger than
 * [spillThresholdBytes] to temporary files in [stagingDirectory] and deleting them in `finally`
 * blocks), deduplicates via [RestoreFingerprinter], applies [RestoreContentSelection] filters, and
 * records partial-failure warnings for malformed entries without aborting valid messages.
 */
class JsonMessageBackupImporter(
    private val fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
    private val stagingDirectory: File? = null,
    private val spillThresholdBytes: Int = DEFAULT_SPILL_THRESHOLD_BYTES,
) {
    private val partDecoder =
        BackupBase64PartDecoder(
            stagingDirectory = stagingDirectory,
            spillThresholdBytes = spillThresholdBytes,
            tempFilePrefix = TEMP_PART_PREFIX,
        )

    suspend fun scanPreview(inputStream: InputStream): RestoreArchivePreview = JsonMessageBackupPreviewScanner.scanPreview(inputStream)

    suspend fun importStream(
        inputStream: InputStream,
        restoreStore: SmsRestoreStore,
        overwriteExisting: Boolean = false,
        onProgress: ((XmlImportProgress) -> Unit)? = null,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): XmlImportReport {
        if (!contentSelection.includeSms) {
            return XmlImportReport()
        }
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        val state =
            BackupImportSession.create(
                fingerprinter = fingerprinter,
                restoreStore = restoreStore,
                overwriteExisting = overwriteExisting,
                contentSelection = contentSelection,
                onProgress = onProgress,
            )

        restoreStore.openSmsRestoreSession().use { smsSession ->
            when (reader.peek()) {
                JsonToken.BEGIN_ARRAY -> importFossifyArray(reader, smsSession, state)
                JsonToken.BEGIN_OBJECT -> importPlaintextObject(reader, smsSession, state)
                else -> throw IOException("Unsupported JSON backup root element. Expected array or object.")
            }
            state.flushSmsBatch(smsSession)
        }

        state.flushPendingMms()
        state.emitProgress(force = true)
        return state.toReport()
    }

    private suspend fun importFossifyArray(
        reader: JsonReader,
        smsSession: SmsRestoreSession,
        state: BackupImportSession,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            state.processed++
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                state.recordMalformed("Skipped malformed non-object entry in JSON backup.")
                continue
            }
            val parsed = readFossifyRecord(reader, state.contentSelection)
            when (parsed) {
                is ParsedFossifyRecord.Sms -> state.enqueueSms(parsed.record, smsSession)
                is ParsedFossifyRecord.Mms -> {
                    parsed.mms.use { staged ->
                        state.persistMms(staged)
                    }
                }
                is ParsedFossifyRecord.Malformed -> state.recordMalformed(parsed.warning)
                ParsedFossifyRecord.FilteredOut -> Unit
            }
            state.emitProgress(force = false)
        }
        reader.endArray()
    }

    private suspend fun importPlaintextObject(
        reader: JsonReader,
        smsSession: SmsRestoreSession,
        state: BackupImportSession,
    ) {
        var sawMessages = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "format" -> {
                    val format = JsonBackupFieldReader.readNullableString(reader)
                    if (format != null && format != PLAINTEXT_JSON_FORMAT_V1) {
                        throw IOException("Unsupported JSON backup format: $format")
                    }
                }
                "messages" -> {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw IOException("JSON backup 'messages' field must be an array.")
                    }
                    sawMessages = true
                    importPlaintextMessagesArray(reader, smsSession, state)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!sawMessages) {
            throw IOException("JSON backup is missing 'messages' array.")
        }
    }

    private suspend fun importPlaintextMessagesArray(
        reader: JsonReader,
        smsSession: SmsRestoreSession,
        state: BackupImportSession,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            state.processed++
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                state.recordMalformed("Skipped malformed non-object message in JSON backup.")
                continue
            }
            val record = JsonBackupFieldReader.readPlaintextSmsRecord(reader)
            if (record == null) {
                state.recordMalformed("Skipped malformed SMS record with missing sender or timestamp.")
            } else {
                state.enqueueSms(record, smsSession)
            }
            state.emitProgress(force = false)
        }
        reader.endArray()
    }

    @Suppress("CyclomaticComplexMethod")
    private fun readFossifyRecord(
        reader: JsonReader,
        contentSelection: RestoreContentSelection,
    ): ParsedFossifyRecord {
        val builder = FossifyRecordBuilder()
        var returned = false
        try {
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "backup_type", "backupType" -> builder.explicitKind = JsonBackupFieldReader.readNullableString(reader)
                    "type" -> readFossifyTypeField(reader, builder)
                    "address" -> builder.address = JsonBackupFieldReader.readNullableString(reader)
                    "body" -> builder.body = JsonBackupFieldReader.readNullableString(reader)
                    "date" -> builder.rawDate = JsonBackupFieldReader.readNullableLong(reader)
                    "subscription_id", "sub_id", "subscriptionId" -> builder.simSlot = JsonBackupFieldReader.readNullableInt(reader)
                    "msg_box", "messageBox" -> {
                        builder.hasMmsFields = true
                        builder.messageBox = JsonBackupFieldReader.readNullableInt(reader)
                    }
                    "m_id", "messageId" -> {
                        builder.messageId = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                    }
                    "sub", "subject" -> {
                        builder.subject = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                    }
                    "addresses" -> {
                        builder.hasMmsFields = true
                        JsonBackupFieldReader.readFossifyAddressList(reader, builder.addresses)
                    }
                    "parts" -> {
                        builder.hasMmsFields = true
                        val knownDateMs = builder.rawDate?.let(::normalizeBackupMmsTimestamp)
                        val skipMedia =
                            !contentSelection.includeMmsAttachments ||
                                (knownDateMs != null && !contentSelection.matchesTimestamp(knownDateMs))
                        readFossifyParts(reader, builder, includeAttachments = !skipMedia)
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            val result = builder.build(contentSelection)
            returned = result is ParsedFossifyRecord.Mms
            return result
        } finally {
            if (!returned) {
                builder.closeStagedAttachments()
            }
        }
    }

    private fun readFossifyTypeField(
        reader: JsonReader,
        builder: FossifyRecordBuilder,
    ) {
        val raw = JsonBackupFieldReader.readNullableString(reader)?.trim() ?: return
        val asInt = raw.toIntOrNull()
        if (asInt != null) {
            builder.smsType = asInt
        } else {
            builder.explicitKind = raw
        }
    }

    private fun readFossifyParts(
        reader: JsonReader,
        builder: FossifyRecordBuilder,
        includeAttachments: Boolean,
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
            readSingleFossifyPart(reader, builder, includeAttachments)
        }
        reader.endArray()
    }

    @Suppress("CyclomaticComplexMethod")
    private fun readSingleFossifyPart(
        reader: JsonReader,
        builder: FossifyRecordBuilder,
        includeAttachments: Boolean,
    ) {
        var ct = ""
        var seq: Int? = null
        var name: String? = null
        var cl: String? = null
        var fn: String? = null
        var text: String? = null
        var data: String? = null
        var hasBinaryData = false

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "ct", "contentType", "content_type" -> ct = JsonBackupFieldReader.readNullableString(reader)?.trim().orEmpty()
                "seq" -> seq = JsonBackupFieldReader.readNullableInt(reader)
                "name" -> name = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                "cl", "contentLocation", "content_location" -> {
                    cl = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                }
                "fn" -> fn = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                "text" -> text = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it != "null" }
                "data" -> {
                    if (includeAttachments) {
                        data = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }
                        hasBinaryData = data != null
                    } else {
                        hasBinaryData = hasBinaryData || reader.peek() == JsonToken.STRING
                        reader.skipValue()
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        if (ct.isEmpty() || ct.equals("application/smil", ignoreCase = true)) return
        val effectiveSeq = seq ?: builder.seqCounter
        val effectiveName = name ?: cl ?: fn
        appendFossifyPart(builder, effectiveSeq, ct, effectiveName, text, data, hasBinaryData, includeAttachments)
        builder.seqCounter++
    }

    @Suppress("LongParameterList")
    private fun appendFossifyPart(
        builder: FossifyRecordBuilder,
        seq: Int,
        contentType: String,
        fileName: String?,
        text: String?,
        base64Data: String?,
        hasBinaryData: Boolean,
        includeAttachments: Boolean,
    ) {
        if (base64Data != null && includeAttachments) {
            val decoded = partDecoder.decodeOrNull(base64Data)
            if (decoded != null) {
                val existing = builder.stagedAttachments.putIfAbsent(decoded.sha256Hex, decoded.staged)
                if (existing != null) {
                    decoded.staged.close()
                }
                builder.parts +=
                    MmsPartRecord(
                        seq = seq,
                        contentType = contentType,
                        fileName = fileName.orEmpty(),
                        inlineText = null,
                        blobSha256 = decoded.sha256Hex,
                        byteSize = decoded.byteSize,
                    )
            } else {
                builder.missingAttachments++
                val label = fileName?.takeIf { it.isNotBlank() } ?: contentType
                builder.warnings.add(
                    "Skipped malformed base64 media in MMS part '$label'; restored metadata only.",
                )
                builder.parts +=
                    MmsPartRecord(
                        seq = seq,
                        contentType = contentType,
                        fileName = fileName.orEmpty(),
                        inlineText = text,
                        blobSha256 = null,
                        byteSize = 0L,
                    )
            }
        } else if (!hasBinaryData) {
            val textBytes = text?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L
            builder.parts +=
                MmsPartRecord(
                    seq = seq,
                    contentType = contentType,
                    fileName = fileName.orEmpty(),
                    inlineText = text,
                    blobSha256 = null,
                    byteSize = textBytes,
                )
        }
    }

    private sealed interface ParsedFossifyRecord {
        data class Sms(
            val record: SmsMessageRecord,
        ) : ParsedFossifyRecord

        data class Mms(
            val mms: ParsedBackupMms,
        ) : ParsedFossifyRecord

        data class Malformed(
            val warning: String,
        ) : ParsedFossifyRecord

        data object FilteredOut : ParsedFossifyRecord
    }

    private class FossifyRecordBuilder {
        var explicitKind: String? = null
        var hasMmsFields: Boolean = false
        var address: String? = null
        var body: String? = null
        var rawDate: Long? = null
        var smsType: Int? = null
        var simSlot: Int? = null
        var messageBox: Int? = null
        var messageId: String? = null
        var subject: String? = null
        val addresses = mutableListOf<MmsAddressRecord>()
        val parts = mutableListOf<MmsPartRecord>()
        val stagedAttachments = HashMap<String, StagedBackupAttachment>()
        val warnings = mutableListOf<String>()
        var missingAttachments: Int = 0
        var seqCounter: Int = 0

        fun build(contentSelection: RestoreContentSelection): ParsedFossifyRecord =
            if (isFossifyMmsRecord(explicitKind, hasMmsFields)) {
                buildMms(contentSelection)
            } else {
                buildSms()
            }

        private fun buildSms(): ParsedFossifyRecord {
            val cleanAddress = address?.trim().orEmpty()
            val timestampMs = rawDate
            if (cleanAddress.isEmpty() || timestampMs == null || timestampMs <= 0L) {
                return ParsedFossifyRecord.Malformed("Skipped malformed SMS record in JSON backup.")
            }
            val resolvedType = smsType?.takeIf { it > 0 } ?: Telephony.Sms.MESSAGE_TYPE_INBOX
            val resolvedSim = simSlot?.takeIf { it > 0 } ?: 1
            return ParsedFossifyRecord.Sms(
                SmsMessageRecord(
                    address = cleanAddress,
                    body = body.orEmpty(),
                    timestampEpochMs = timestampMs,
                    isIncoming = resolvedType == Telephony.Sms.MESSAGE_TYPE_INBOX,
                    simSlot = resolvedSim,
                    smsType = resolvedType,
                ),
            )
        }

        private fun buildMms(contentSelection: RestoreContentSelection): ParsedFossifyRecord {
            val timestampMs = rawDate?.let(::normalizeBackupMmsTimestamp)?.takeIf { it > 0L }
            val hasContent = addresses.isNotEmpty() || parts.isNotEmpty()
            if (timestampMs == null || !hasContent) {
                return ParsedFossifyRecord.Malformed("Skipped malformed MMS record in JSON backup.")
            }
            if (!contentSelection.matchesTimestamp(timestampMs)) {
                return ParsedFossifyRecord.FilteredOut
            }
            val resolvedBox = messageBox?.takeIf { it > 0 } ?: Telephony.Mms.MESSAGE_BOX_INBOX
            val resolvedSim = simSlot?.takeIf { it > 0 } ?: 1
            val record =
                MmsMessageRecord(
                    timestampEpochMs = timestampMs,
                    messageBox = resolvedBox,
                    messageId = messageId,
                    subject = subject,
                    addresses = addresses,
                    parts = parts,
                    simSlot = resolvedSim,
                )
            if (!contentSelection.matchesConversation(RestoreConversationKeyNormalizer.mmsKey(record))) {
                return ParsedFossifyRecord.FilteredOut
            }
            val attachmentSource =
                if (stagedAttachments.isEmpty()) {
                    null
                } else {
                    StagedBackupAttachmentSource(stagedAttachments, formatLabel = FORMAT_LABEL)
                }
            return ParsedFossifyRecord.Mms(
                ParsedBackupMms(
                    record = record,
                    attachmentSource = attachmentSource,
                    missingAttachments = missingAttachments,
                    warnings = warnings,
                ),
            )
        }

        fun closeStagedAttachments() {
            stagedAttachments.values.forEach { it.close() }
            stagedAttachments.clear()
        }
    }

    companion object {
        private const val FORMAT_LABEL = "JSON"
        private const val TEMP_PART_PREFIX = "json-mms-part-"
        const val DEFAULT_SPILL_THRESHOLD_BYTES: Int = SmsBackupRestoreXmlImporter.DEFAULT_SPILL_THRESHOLD_BYTES
    }
}
