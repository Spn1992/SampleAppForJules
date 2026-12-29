package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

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

    suspend inline fun readPlaintextMessagesEnvelope(
        reader: JsonReader,
        onMessagesArray: () -> Unit,
    ) {
        var sawMessages = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "format" -> {
                    val format = readNullableString(reader)
                    if (format != null && format != PLAINTEXT_JSON_FORMAT_V1) {
                        throw IOException("Unsupported JSON backup format: $format")
                    }
                }
                "messages" -> {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw IOException("JSON backup 'messages' field must be an array.")
                    }
                    sawMessages = true
                    onMessagesArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!sawMessages) {
            throw IOException("JSON backup is missing 'messages' array.")
        }
    }

    inline fun forEachJsonObjectInArray(
        reader: JsonReader,
        onObject: () -> Unit,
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
            onObject()
        }
        reader.endArray()
    }

    inline fun forEachFossifyAddress(
        reader: JsonReader,
        onAddress: (type: Int, address: String) -> Unit,
    ) {
        forEachJsonObjectInArray(reader) {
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
                onAddress(addrType, addr)
            }
        }
    }

    fun readFossifyAddressList(
        reader: JsonReader,
        target: MutableList<MmsAddressRecord>,
    ) {
        forEachFossifyAddress(reader) { addrType, addr ->
            target += MmsAddressRecord(type = addrType, address = addr)
        }
    }
}
