package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.PlaintextAttachmentSource
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64

internal enum class PlaintextBackupStreamFormat {
    XML,
    JSON,
}

private const val FORMAT_PEEK_LIMIT_BYTES = 4096
private const val UTF8_BOM_0 = 0xEF
private const val UTF8_BOM_1 = 0xBB
private const val UTF8_BOM_2 = 0xBF
private const val ASCII_SPACE = 0x20
private const val ASCII_TAB = 0x09
private const val ASCII_LF = 0x0A
private const val ASCII_CR = 0x0D
private val ASCII_WHITESPACE_BYTES = intArrayOf(ASCII_SPACE, ASCII_TAB, ASCII_LF, ASCII_CR)
private const val ASCII_LT = '<'.code
private const val ASCII_LBRACKET = '['.code
private const val ASCII_LBRACE = '{'.code
private const val MMS_SECONDS_UPPER_BOUND = 99_999_999_999L
private const val SHA256_HEX_LENGTH = 64
private const val ASCII_MAX = 0x7F
private const val INVALID_BASE64_BYTE = 0xFF
private const val BASE64_WHITESPACE = " \n\r\t"
private const val TEMP_PART_PREFIX = "json-mms-part-"
private const val TEMP_PART_SUFFIX = ".bin"
internal const val PLAINTEXT_JSON_FORMAT_V1 = "mysmsapp_plaintext_v1"

/**
 * Peeks at the leading significant byte of [inputStream] (consuming an optional UTF-8 BOM and
 * skipping leading ASCII whitespace without losing bytes) to classify it as XML or JSON.
 */
internal fun detectPlaintextBackupStreamFormat(inputStream: InputStream): Pair<PlaintextBackupStreamFormat, InputStream> {
    val buffered =
        if (inputStream is BufferedInputStream) {
            inputStream
        } else {
            BufferedInputStream(inputStream)
        }
    stripOptionalUtf8Bom(buffered)
    buffered.mark(FORMAT_PEEK_LIMIT_BYTES)
    var scanned = 0
    var firstByte = -1
    while (scanned < FORMAT_PEEK_LIMIT_BYTES) {
        val next = buffered.read()
        if (next < 0) break
        scanned++
        if (next !in ASCII_WHITESPACE_BYTES) {
            firstByte = next
            break
        }
    }
    buffered.reset()
    val format =
        when (firstByte) {
            ASCII_LT -> PlaintextBackupStreamFormat.XML
            ASCII_LBRACKET, ASCII_LBRACE -> PlaintextBackupStreamFormat.JSON
            else -> throw IOException("Unsupported backup file format. Expected an XML or JSON backup.")
        }
    return format to buffered
}

private fun stripOptionalUtf8Bom(buffered: BufferedInputStream) {
    buffered.mark(3)
    val b0 = buffered.read()
    val b1 = if (b0 == UTF8_BOM_0) buffered.read() else -1
    val b2 = if (b1 == UTF8_BOM_1) buffered.read() else -1
    if (b0 != UTF8_BOM_0 || b1 != UTF8_BOM_1 || b2 != UTF8_BOM_2) {
        buffered.reset()
    }
}

internal fun normalizeJsonMmsTimestamp(rawDate: Long): Long = if (rawDate in 1L..MMS_SECONDS_UPPER_BOUND) rawDate * 1_000L else rawDate

internal fun isFossifyMmsRecord(
    explicitKind: String?,
    hasMmsFields: Boolean,
): Boolean {
    val kindHint = explicitKind?.lowercase()
    return when {
        kindHint == "mms" || kindHint?.contains("mmsbackup") == true -> true
        kindHint == "sms" || kindHint?.contains("smsbackup") == true -> false
        else -> hasMmsFields
    }
}

internal suspend fun scanUnifiedMessageBackupPreview(inputStream: InputStream): RestoreArchivePreview {
    val (format, stream) = detectPlaintextBackupStreamFormat(inputStream)
    return when (format) {
        PlaintextBackupStreamFormat.XML -> SmsBackupRestoreXmlImporter().scanPreview(stream)
        PlaintextBackupStreamFormat.JSON -> JsonMessageBackupImporter().scanPreview(stream)
    }
}

@Suppress("LongParameterList")
internal suspend fun importUnifiedMessageBackupStream(
    inputStream: InputStream,
    restoreStore: SmsRestoreStore,
    overwriteExisting: Boolean,
    stagingDirectory: File?,
    onProgress: ((XmlImportProgress) -> Unit)?,
    contentSelection: RestoreContentSelection,
): XmlImportReport {
    val (format, stream) = detectPlaintextBackupStreamFormat(inputStream)
    return when (format) {
        PlaintextBackupStreamFormat.XML ->
            SmsBackupRestoreXmlImporter(stagingDirectory = stagingDirectory).importStream(
                inputStream = stream,
                restoreStore = restoreStore,
                overwriteExisting = overwriteExisting,
                onProgress = onProgress,
                contentSelection = contentSelection,
            )
        PlaintextBackupStreamFormat.JSON ->
            JsonMessageBackupImporter(stagingDirectory = stagingDirectory).importStream(
                inputStream = stream,
                restoreStore = restoreStore,
                overwriteExisting = overwriteExisting,
                onProgress = onProgress,
                contentSelection = contentSelection,
            )
    }
}

internal object JsonBackupFieldReader {
    fun readNullableString(reader: JsonReader): String? =
        when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            else -> {
                reader.skipValue()
                null
            }
        }

    fun readNullableLong(reader: JsonReader): Long? =
        when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.NUMBER, JsonToken.STRING -> reader.nextString().trim().toLongOrNull()
            else -> {
                reader.skipValue()
                null
            }
        }

    fun readNullableInt(reader: JsonReader): Int? =
        when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.NUMBER, JsonToken.STRING ->
                reader
                    .nextString()
                    .trim()
                    .toLongOrNull()
                    ?.toInt()
            else -> {
                reader.skipValue()
                null
            }
        }

    fun parsePlaintextDirectionToSmsType(direction: String?): Int =
        when (direction?.trim()?.uppercase()) {
            "SENT" -> Telephony.Sms.MESSAGE_TYPE_SENT
            "DRAFT" -> Telephony.Sms.MESSAGE_TYPE_DRAFT
            "OUTBOX" -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
            "FAILED" -> Telephony.Sms.MESSAGE_TYPE_FAILED
            "QUEUED" -> Telephony.Sms.MESSAGE_TYPE_QUEUED
            else -> Telephony.Sms.MESSAGE_TYPE_INBOX
        }

    fun parseIsoTimestampEpochMs(rawIso: String?): Long? {
        val trimmed = rawIso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            try {
                Instant.parse(trimmed).toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }

    fun readPlaintextSmsRecord(reader: JsonReader): SmsMessageRecord? {
        var sender = ""
        var timestampEpochMs: Long? = null
        var timestampIso: String? = null
        var direction: String? = null
        var category: String? = null
        var body = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "sender", "address" -> sender = readNullableString(reader)?.trim().orEmpty()
                "timestampEpochMs" -> timestampEpochMs = readNullableLong(reader)
                "timestampIso" -> timestampIso = readNullableString(reader)
                "direction" -> direction = readNullableString(reader)
                "category" -> category = readNullableString(reader)
                "body" -> body = readNullableString(reader).orEmpty()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        val resolvedTimestamp = timestampEpochMs?.takeIf { it > 0L } ?: parseIsoTimestampEpochMs(timestampIso)
        if (sender.isEmpty() || resolvedTimestamp == null || resolvedTimestamp <= 0L) return null
        val smsType = parsePlaintextDirectionToSmsType(direction)
        return SmsMessageRecord(
            address = sender,
            body = body,
            timestampEpochMs = resolvedTimestamp,
            isIncoming = smsType == Telephony.Sms.MESSAGE_TYPE_INBOX,
            category = category?.takeIf { it.isNotBlank() } ?: "PERSONAL",
            simSlot = 1,
            smsType = smsType,
        )
    }

    fun readFossifyAddressList(
        reader: JsonReader,
        target: MutableList<MmsAddressRecord>,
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
                    "address" -> addr = readNullableString(reader)?.trim().orEmpty()
                    "type" -> addrType = readNullableInt(reader) ?: MmsAddressRole.TYPE_FROM
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                target += MmsAddressRecord(type = addrType, address = addr)
            }
        }
        reader.endArray()
    }
}

internal fun fingerprintJsonMmsRecord(
    fingerprinter: RestoreFingerprinter,
    record: MmsMessageRecord,
): String {
    val partDigests =
        record.parts.map { part ->
            val binarySha =
                part.blobSha256
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { it.length == SHA256_HEX_LENGTH }
            if (binarySha != null) {
                MmsPartDigest(
                    contentType = part.contentType,
                    payloadSha256Hex = binarySha,
                    fileName = part.fileName,
                    byteSize = part.byteSize.coerceAtLeast(0L),
                )
            } else {
                val hashed = PartPayloadHasher.hashTextNfc(part.inlineText.orEmpty())
                MmsPartDigest(
                    contentType = part.contentType,
                    payloadSha256Hex = hashed.sha256Hex,
                    fileName = part.fileName,
                    byteSize = hashed.byteSize,
                )
            }
        }
    return fingerprinter
        .fingerprintMms(
            MmsFingerprintInput(
                messageId = record.messageId,
                transactionId = null,
                timestamp = EpochMillis(record.timestampEpochMs),
                messageBox = record.messageBox,
                subject = record.subject,
                addresses = record.addresses.map { MmsAddressRole(type = it.type, address = it.address) },
                parts = partDigests,
            ),
        ).value
}

internal sealed interface StagedJsonAttachment : Closeable {
    fun openInputStream(): InputStream

    class InMemory(
        private val bytes: ByteArray,
    ) : StagedJsonAttachment {
        override fun openInputStream(): InputStream = ByteArrayInputStream(bytes)

        override fun close() = Unit
    }

    class TempFile(
        private val file: File,
    ) : StagedJsonAttachment {
        override fun openInputStream(): InputStream = file.inputStream()

        override fun close() {
            runCatching { file.delete() }
        }
    }
}

internal class StagedJsonAttachmentSource(
    private val attachments: Map<String, StagedJsonAttachment>,
) : PlaintextAttachmentSource,
    Closeable {
    override fun attachmentExists(sha256Hex: String): Boolean = attachments.containsKey(sha256Hex.lowercase())

    override fun openAttachmentInputStream(sha256Hex: String): InputStream {
        val staged =
            attachments[sha256Hex.lowercase()]
                ?: throw IOException("Missing staged JSON attachment for digest $sha256Hex")
        return staged.openInputStream()
    }

    override fun close() {
        attachments.values.forEach { it.close() }
    }
}

internal data class DecodedJsonPart(
    val sha256Hex: String,
    val byteSize: Long,
    val staged: StagedJsonAttachment,
)

internal class ParsedJsonMms(
    val record: MmsMessageRecord,
    val attachmentSource: StagedJsonAttachmentSource?,
    val missingAttachments: Int,
    val warnings: List<String>,
) : Closeable {
    override fun close() {
        attachmentSource?.close()
    }
}

internal class JsonBase64PartDecoder(
    private val stagingDirectory: File?,
    private val spillThresholdBytes: Int,
) {
    fun decodeOrNull(base64Data: String): DecodedJsonPart? =
        try {
            decode(base64Data)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun decode(base64Data: String): DecodedJsonPart {
        var tempFile: File? = null
        var fileOut: FileOutputStream? = null
        var memoryOut: ByteArrayOutputStream? = ByteArrayOutputStream()
        var totalBytes = 0L
        var succeeded = false
        try {
            val decoderStream = Base64.getDecoder().wrap(WhitespaceStrippingAsciiStream(base64Data))
            val buffer = ByteArray(PartPayloadHasher.BUFFER_SIZE_BYTES)
            while (true) {
                val read = decoderStream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (fileOut == null && totalBytes + read > spillThresholdBytes) {
                    val (spilled, out) = spillMemoryBufferToTempFile(memoryOut)
                    tempFile = spilled
                    fileOut = out
                    memoryOut = null
                }
                writeDecodedChunk(fileOut, memoryOut, buffer, read)
                totalBytes += read
            }
            fileOut?.close()
            fileOut = null
            val decoded = finalizeDecodedPart(tempFile, memoryOut)
            succeeded = true
            return decoded
        } finally {
            runCatching { fileOut?.close() }
            if (!succeeded) {
                runCatching { tempFile?.delete() }
            }
        }
    }

    private fun spillMemoryBufferToTempFile(memoryOut: ByteArrayOutputStream?): Pair<File, FileOutputStream> {
        val dir =
            stagingDirectory?.apply {
                if (!exists()) mkdirs()
            }
        val spilled = File.createTempFile(TEMP_PART_PREFIX, TEMP_PART_SUFFIX, dir)
        val out = spilled.outputStream()
        val buffered = memoryOut?.toByteArray()
        if (buffered != null && buffered.isNotEmpty()) {
            out.write(buffered)
        }
        return spilled to out
    }

    private fun writeDecodedChunk(
        fileOut: FileOutputStream?,
        memoryOut: ByteArrayOutputStream?,
        buffer: ByteArray,
        length: Int,
    ) {
        if (fileOut != null) {
            fileOut.write(buffer, 0, length)
        } else {
            memoryOut?.write(buffer, 0, length)
        }
    }

    private fun finalizeDecodedPart(
        spilledFile: File?,
        memoryOut: ByteArrayOutputStream?,
    ): DecodedJsonPart =
        if (spilledFile != null) {
            val digest = spilledFile.inputStream().use { PartPayloadHasher.hashStream(it) }
            DecodedJsonPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedJsonAttachment.TempFile(spilledFile),
            )
        } else {
            val bytes = memoryOut?.toByteArray() ?: ByteArray(0)
            val digest = PartPayloadHasher.hashBytes(bytes)
            DecodedJsonPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedJsonAttachment.InMemory(bytes),
            )
        }

    private class WhitespaceStrippingAsciiStream(
        private val source: String,
    ) : InputStream() {
        private var index = 0

        override fun read(): Int {
            while (index < source.length) {
                val ch = source[index++]
                if (ch in BASE64_WHITESPACE) continue
                val code = ch.code
                return if (code in 0..ASCII_MAX) code else INVALID_BASE64_BYTE
            }
            return -1
        }
    }
}
