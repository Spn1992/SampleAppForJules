package com.mysmsapp.privatesms.core.telephony.mms

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Parsed OMA MMS `m-notification.ind` (`0x82`) WAP push header metadata.
 */
data class MmsNotificationInd(
    val transactionId: String,
    val mmsVersion: Int = DEFAULT_MMS_VERSION_1_2,
    val fromAddress: String? = null,
    val subject: String? = null,
    val contentLocation: String,
    val messageSize: Long = 0L,
    val expiryEpochSeconds: Long = 0L,
    val messageClass: String = "personal",
    val messageId: String? = null,
    val dateSent: EpochMillis = EpochMillis.ZERO,
) {
    companion object {
        const val MESSAGE_TYPE_NOTIFICATION_IND = 0x82 // 130
        const val DEFAULT_MMS_VERSION_1_2 = 0x12 // 18
    }
}

/**
 * Pure-Kotlin OMA-TS-MMS_ENC (`WAP-209-MMSEncapsulation`) decoder for inbound `WAP_PUSH_DELIVER`
 * `m-notification.ind` (`0x82`) PDUs. Uses zero reflection or `@SystemApi` calls.
 */
object MmsNotificationIndParser {
    private const val HEADER_DATE = 0x85
    private const val HEADER_EXPIRY = 0x88
    private const val HEADER_FROM = 0x89
    private const val HEADER_MESSAGE_CLASS = 0x8A
    private const val HEADER_MESSAGE_ID = 0x8B
    private const val HEADER_MESSAGE_TYPE = 0x8C
    private const val HEADER_MMS_VERSION = 0x8D
    private const val HEADER_MESSAGE_SIZE = 0x8E
    private const val HEADER_SUBJECT = 0x96
    private const val HEADER_TRANSACTION_ID = 0x98
    private const val HEADER_CONTENT_LOCATION = 0x83

    private const val TOKEN_ADDRESS_PRESENT = 0x80
    private const val TOKEN_INSERT_ADDRESS = 0x81
    private const val TOKEN_EXPIRY_ABSOLUTE = 0x80
    private const val TOKEN_EXPIRY_RELATIVE = 0x81

    private const val QUOTE = 0x7F

    fun parse(
        pduBytes: ByteArray,
        receivedAtEpochSeconds: Long = System.currentTimeMillis() / 1000L,
    ): MmsNotificationInd? {
        if (pduBytes.isEmpty()) return null
        val reader = PduByteReader(pduBytes)

        var messageType: Int? = null
        var transactionId: String? = null
        var mmsVersion = MmsNotificationInd.DEFAULT_MMS_VERSION_1_2
        var fromAddress: String? = null
        var subject: String? = null
        var contentLocation: String? = null
        var messageSize = 0L
        var expirySeconds = 0L
        var messageClass = "personal"
        var messageId: String? = null
        var dateSent = EpochMillis.ZERO

        while (reader.hasRemaining()) {
            val rawHeader = reader.peekByte()
            if (rawHeader < 0) break

            // Textual extension header name (e.g. X-...)
            if ((rawHeader and 0x80) == 0) {
                reader.readTextString() ?: return null
                reader.readTextString() ?: return null
                continue
            }

            val header = reader.readByte()
            when (header) {
                HEADER_MESSAGE_TYPE -> {
                    val type = reader.readByte()
                    if (type < 0) return null
                    messageType = type
                    if (type != MmsNotificationInd.MESSAGE_TYPE_NOTIFICATION_IND) {
                        return null
                    }
                }

                HEADER_TRANSACTION_ID -> {
                    transactionId = reader.readTextString()?.takeIf { it.isNotBlank() }
                }

                HEADER_MMS_VERSION -> {
                    mmsVersion = reader.readShortInteger() ?: MmsNotificationInd.DEFAULT_MMS_VERSION_1_2
                }

                HEADER_FROM -> {
                    val valueLen = reader.readValueLength() ?: return null
                    val endPos = (reader.position + valueLen).coerceAtMost(pduBytes.size)
                    if (reader.position < endPos) {
                        when (reader.readByte()) {
                            TOKEN_ADDRESS_PRESENT -> {
                                val rawAddr = reader.readEncodedString(maxEnd = endPos)
                                fromAddress = cleanMmsAddress(rawAddr)
                            }
                            TOKEN_INSERT_ADDRESS -> {
                                fromAddress = null
                            }
                        }
                    }
                    reader.position = endPos
                }

                HEADER_SUBJECT -> {
                    subject = reader.readEncodedString()?.takeIf { it.isNotBlank() }
                }

                HEADER_CONTENT_LOCATION -> {
                    contentLocation = reader.readTextString()?.takeIf { it.isNotBlank() }
                }

                HEADER_MESSAGE_SIZE -> {
                    messageSize = reader.readLongInteger() ?: 0L
                }

                HEADER_EXPIRY -> {
                    val valueLen = reader.readValueLength() ?: return null
                    val endPos = (reader.position + valueLen).coerceAtMost(pduBytes.size)
                    if (reader.position < endPos) {
                        val token = reader.readByte()
                        val rawExpiry = reader.readLongInteger() ?: 0L
                        expirySeconds =
                            when (token) {
                                TOKEN_EXPIRY_ABSOLUTE -> rawExpiry
                                TOKEN_EXPIRY_RELATIVE -> receivedAtEpochSeconds + rawExpiry
                                else -> rawExpiry
                            }
                    }
                    reader.position = endPos
                }

                HEADER_MESSAGE_CLASS -> {
                    val next = reader.peekByte()
                    messageClass =
                        when {
                            next < 0 -> "personal"
                            (next and 0x80) != 0 -> {
                                when (reader.readByte()) {
                                    0x80 -> "personal"
                                    0x81 -> "advertisement"
                                    0x82 -> "informational"
                                    0x83 -> "auto"
                                    else -> "personal"
                                }
                            }
                            else -> reader.readTextString()?.ifBlank { "personal" } ?: "personal"
                        }
                }

                HEADER_DATE -> {
                    val seconds = reader.readLongInteger() ?: 0L
                    if (seconds > 0L) {
                        dateSent = EpochMillis.fromMmsProvider(seconds)
                    }
                }

                HEADER_MESSAGE_ID -> {
                    messageId = reader.readTextString()?.takeIf { it.isNotBlank() }
                }

                else -> {
                    if (!reader.skipWspFieldValue()) {
                        break
                    }
                }
            }
        }

        if (messageType != MmsNotificationInd.MESSAGE_TYPE_NOTIFICATION_IND) {
            return null
        }
        val resolvedLocation = contentLocation ?: return null
        val resolvedTxId = transactionId ?: "tx-${resolvedLocation.hashCode().toUInt().toString(16)}"

        return MmsNotificationInd(
            transactionId = resolvedTxId,
            mmsVersion = mmsVersion,
            fromAddress = fromAddress,
            subject = subject,
            contentLocation = resolvedLocation,
            messageSize = messageSize,
            expiryEpochSeconds = expirySeconds,
            messageClass = messageClass,
            messageId = messageId,
            dateSent = dateSent,
        )
    }

    /**
     * Encodes an OMA `m-notification.ind` (`0x82`) binary PDU for deterministic round-trip
     * verification and Robolectric `WAP_PUSH_DELIVER` broadcast testing.
     */
    fun encode(notificationInd: MmsNotificationInd): ByteArray {
        val out = ByteArrayOutputStream()

        // X-Mms-Message-Type: m-notification.ind (0x82)
        out.write(HEADER_MESSAGE_TYPE)
        out.write(MmsNotificationInd.MESSAGE_TYPE_NOTIFICATION_IND)

        // X-Mms-Transaction-Id
        out.write(HEADER_TRANSACTION_ID)
        writeNullTerminatedAscii(out, notificationInd.transactionId)

        // X-Mms-MMS-Version (Short-integer: 0x80 | version)
        out.write(HEADER_MMS_VERSION)
        out.write(0x80 or (notificationInd.mmsVersion and 0x7F))

        // From
        if (!notificationInd.fromAddress.isNullOrBlank()) {
            val addrBytes = "${notificationInd.fromAddress}/TYPE=PLMN".toByteArray(StandardCharsets.UTF_8)
            val fieldPayloadLen = 1 + addrBytes.size + 1 // token + string + NUL
            out.write(HEADER_FROM)
            writeValueLength(out, fieldPayloadLen)
            out.write(TOKEN_ADDRESS_PRESENT)
            out.write(addrBytes)
            out.write(0)
        }

        // Subject (UTF-8 Encoded-string-value)
        if (!notificationInd.subject.isNullOrBlank()) {
            val subjectBytes = notificationInd.subject.toByteArray(StandardCharsets.UTF_8)
            out.write(HEADER_SUBJECT)
            writeValueLength(out, 1 + subjectBytes.size + 1)
            out.write(0xEA) // 0x80 | 106 (UTF-8 MIBenum)
            out.write(subjectBytes)
            out.write(0)
        }

        // Date (carrier sent timestamp in epoch seconds)
        val sentSeconds = notificationInd.dateSent.toMmsProviderSeconds()
        if (sentSeconds > 0L) {
            out.write(HEADER_DATE)
            writeLongInteger(out, sentSeconds)
        }

        // Message-ID
        if (!notificationInd.messageId.isNullOrBlank()) {
            out.write(HEADER_MESSAGE_ID)
            writeNullTerminatedAscii(out, notificationInd.messageId)
        }

        // X-Mms-Message-Class
        out.write(HEADER_MESSAGE_CLASS)
        val classToken =
            when (notificationInd.messageClass) {
                "advertisement" -> 0x81
                "informational" -> 0x82
                "auto" -> 0x83
                else -> 0x80
            }
        out.write(classToken)

        // X-Mms-Message-Size
        if (notificationInd.messageSize > 0L) {
            out.write(HEADER_MESSAGE_SIZE)
            writeLongInteger(out, notificationInd.messageSize)
        }

        // X-Mms-Expiry (Absolute token 0x80)
        if (notificationInd.expiryEpochSeconds > 0L) {
            val expiryLongBytes = encodeLongIntegerBytes(notificationInd.expiryEpochSeconds)
            out.write(HEADER_EXPIRY)
            writeValueLength(out, 1 + expiryLongBytes.size)
            out.write(TOKEN_EXPIRY_ABSOLUTE)
            out.write(expiryLongBytes)
        }

        // X-Mms-Content-Location
        out.write(HEADER_CONTENT_LOCATION)
        writeNullTerminatedAscii(out, notificationInd.contentLocation)

        return out.toByteArray()
    }

    private fun cleanMmsAddress(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.substringBefore("/TYPE=").trim().takeIf { it.isNotEmpty() }
    }

    private fun writeNullTerminatedAscii(
        out: ByteArrayOutputStream,
        text: String,
    ) {
        out.write(text.toByteArray(StandardCharsets.UTF_8))
        out.write(0)
    }

    private fun writeValueLength(
        out: ByteArrayOutputStream,
        length: Int,
    ) {
        if (length <= 30) {
            out.write(length)
        } else {
            out.write(31)
            writeUintvar(out, length)
        }
    }

    private fun writeUintvar(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        val groups = ArrayList<Int>(5)
        var remaining = value
        groups.add(remaining and 0x7F)
        remaining = remaining ushr 7
        while (remaining > 0) {
            groups.add(0x80 or (remaining and 0x7F))
            remaining = remaining ushr 7
        }
        for (i in groups.indices.reversed()) {
            out.write(groups[i])
        }
    }

    private fun writeLongInteger(
        out: ByteArrayOutputStream,
        value: Long,
    ) {
        out.write(encodeLongIntegerBytes(value))
    }

    private fun encodeLongIntegerBytes(value: Long): ByteArray {
        val temp = ArrayList<Byte>(8)
        var remaining = value
        while (remaining > 0L) {
            temp.add((remaining and 0xFFL).toByte())
            remaining = remaining ushr 8
        }
        if (temp.isEmpty()) {
            temp.add(0)
        }
        val result = ByteArray(1 + temp.size)
        result[0] = temp.size.toByte()
        for (i in temp.indices) {
            result[1 + i] = temp[temp.size - 1 - i]
        }
        return result
    }

    private class PduByteReader(
        private val data: ByteArray,
    ) {
        var position: Int = 0

        fun hasRemaining(): Boolean = position < data.size

        fun peekByte(): Int = if (position < data.size) data[position].toInt() and 0xFF else -1

        fun readByte(): Int = if (position < data.size) data[position++].toInt() and 0xFF else -1

        fun readShortInteger(): Int? {
            val b = readByte()
            if (b < 0) return null
            return b and 0x7F
        }

        fun readUintvar(): Int? {
            var result = 0
            var count = 0
            while (count < 5) {
                val b = readByte()
                if (b < 0) return null
                result = (result shl 7) or (b and 0x7F)
                if ((b and 0x80) == 0) {
                    return result
                }
                count++
            }
            return null
        }

        fun readValueLength(): Int? {
            val first = readByte()
            if (first < 0) return null
            return when {
                first <= 30 -> first
                first == 31 -> readUintvar()
                else -> null
            }
        }

        fun readLongInteger(): Long? {
            val len = readByte()
            if (len !in 1..8 || position + len > data.size) return null
            var value = 0L
            repeat(len) {
                value = (value shl 8) or (data[position++].toLong() and 0xFFL)
            }
            return value
        }

        fun readTextString(
            charset: Charset = StandardCharsets.UTF_8,
            maxEnd: Int = data.size,
        ): String? {
            if (position >= maxEnd) return null
            if ((data[position].toInt() and 0xFF) == QUOTE) {
                position++
            }
            val start = position
            while (position < maxEnd && data[position].toInt() != 0) {
                position++
            }
            val bytes = data.copyOfRange(start, position)
            if (position < maxEnd && data[position].toInt() == 0) {
                position++
            }
            return String(bytes, charset)
        }

        fun readEncodedString(maxEnd: Int = data.size): String? {
            val first = peekByte()
            if (first < 0 || position >= maxEnd) return null
            return if (first <= 31) {
                val len = readValueLength() ?: return null
                val boundedEnd = (position + len).coerceAtMost(maxEnd)
                val charsetMib =
                    if ((peekByte() and 0x80) != 0) {
                        readShortInteger() ?: 106
                    } else {
                        readLongInteger()?.toInt() ?: 106
                    }
                val charset = charsetForMibEnum(charsetMib)
                val str = readTextString(charset = charset, maxEnd = boundedEnd)
                position = boundedEnd
                str
            } else {
                readTextString(charset = StandardCharsets.UTF_8, maxEnd = maxEnd)
            }
        }

        fun skipWspFieldValue(): Boolean {
            val first = peekByte()
            if (first < 0) return false
            return when {
                first in 0..30 -> {
                    val len = readByte()
                    if (position + len > data.size) return false
                    position += len
                    true
                }
                first == 31 -> {
                    readByte()
                    val len = readUintvar() ?: return false
                    if (position + len > data.size) return false
                    position += len
                    true
                }
                first in 32..127 -> {
                    readTextString() != null
                }
                else -> {
                    // Short-integer (128..255)
                    readByte()
                    true
                }
            }
        }

        private fun charsetForMibEnum(mibEnum: Int): Charset =
            when (mibEnum) {
                3 -> StandardCharsets.US_ASCII
                4 -> StandardCharsets.ISO_8859_1
                106 -> StandardCharsets.UTF_8
                1013 -> StandardCharsets.UTF_16BE
                1014 -> StandardCharsets.UTF_16LE
                1015 -> StandardCharsets.UTF_16
                else -> StandardCharsets.UTF_8
            }
    }
}

/**
 * Unexported internal `ContentProvider` supplying `content://<applicationId>.mms.staging/<name>`
 * file descriptors to Android's system `SmsManager.downloadMultimediaMessage` service without
 * exposing `file://` URIs or requiring external storage permissions.
 */
class MmsStagingProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val target = resolveSafeStagingFile(ctx, uri)
        target.parentFile?.mkdirs()
        if (!target.exists()) {
            target.createNewFile()
        }
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(target, pfdMode)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "application/vnd.wap.mms-message"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val ctx = context ?: return 0
        val file = runCatching { resolveSafeStagingFile(ctx, uri) }.getOrNull() ?: return 0
        return if (file.exists() && file.delete()) 1 else 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val STAGING_SUBDIR = "mms_staging"
        private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9._-]+$")

        fun authorityFor(context: Context): String = "${context.packageName}.mms.staging"

        fun createStagingUri(
            context: Context,
            mmsId: Long,
        ): Uri {
            val fileName = "mms_download_$mmsId.pdu"
            val dir = File(context.cacheDir, STAGING_SUBDIR).apply { mkdirs() }
            val file = File(dir, fileName)
            if (!file.exists()) {
                runCatching { file.createNewFile() }
            }
            return Uri
                .Builder()
                .scheme("content")
                .authority(authorityFor(context))
                .appendPath(fileName)
                .build()
        }

        internal fun resolveSafeStagingFile(
            context: Context,
            uri: Uri,
        ): File {
            val name =
                uri.lastPathSegment
                    ?.takeIf { SAFE_NAME_REGEX.matches(it) && !it.contains("..") }
                    ?: throw FileNotFoundException("Rejected unsafe MMS staging URI segment")
            val dir = File(context.cacheDir, STAGING_SUBDIR)
            return File(dir, name)
        }
    }
}
