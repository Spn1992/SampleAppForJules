package com.mysmsapp.privatesms.core.telephony

import android.telephony.SmsMessage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.TimeZone

data class DecodedInboundSms(
    val senderAddress: String,
    val body: String,
    val carrierSentEpochMillis: Long,
)

/**
 * Binary envelope codec for multi-part carrier SMS PDUs stored transiently in `inbound_pdu_journal`
 * plus a standards-compliant 3GPP TS 23.040 `SMS-DELIVER` UCS-2 PDU encoder for deterministic tests.
 */
object PduBlobCodec {

    fun encodeSmsPdus(pdus: List<ByteArray>): ByteArray {
        require(pdus.isNotEmpty()) { "At least one SMS PDU segment is required" }
        val totalBytes = 4 + pdus.sumOf { 4 + it.size }
        val buffer = ByteBuffer.allocate(totalBytes)
        buffer.putInt(pdus.size)
        for (pdu in pdus) {
            buffer.putInt(pdu.size)
            buffer.put(pdu)
        }
        return buffer.array()
    }

    fun decodeSmsPdus(blob: ByteArray): List<ByteArray> {
        require(blob.size >= 4) { "Invalid SMS PDU journal envelope" }
        val buffer = ByteBuffer.wrap(blob)
        val count = buffer.int
        require(count in 1..256) { "Unexpected SMS PDU segment count: $count" }
        val result = ArrayList<ByteArray>(count)
        repeat(count) {
            require(buffer.remaining() >= 4) { "Truncated SMS PDU segment length" }
            val len = buffer.int
            require(len >= 0 && buffer.remaining() >= len) { "Truncated SMS PDU segment payload" }
            val bytes = ByteArray(len)
            buffer.get(bytes)
            result.add(bytes)
        }
        return result
    }

    /**
     * Reassembles multi-part SMS PDUs via Android's [SmsMessage.createFromPdu].
     */
    fun parseSmsPdus(
        pdus: List<ByteArray>,
        format: String?,
    ): DecodedInboundSms {
        val resolvedFormat = format?.takeIf { it.isNotBlank() } ?: "3gpp"
        val messages = pdus.mapNotNull { pdu ->
            SmsMessage.createFromPdu(pdu, resolvedFormat)
        }
        require(messages.isNotEmpty()) { "Unable to decode carrier SMS PDU segments" }

        val sender = messages.firstNotNullOfOrNull { msg ->
            msg.displayOriginatingAddress?.takeIf { it.isNotBlank() }
                ?: msg.originatingAddress?.takeIf { it.isNotBlank() }
        } ?: "Unknown"

        val fullBody = messages.joinToString(separator = "") { msg ->
            msg.displayMessageBody ?: msg.messageBody.orEmpty()
        }

        val sentMillis = messages.firstOrNull()?.timestampMillis?.coerceAtLeast(0L) ?: 0L
        return DecodedInboundSms(
            senderAddress = sender,
            body = fullBody,
            carrierSentEpochMillis = sentMillis,
        )
    }

    /**
     * Encodes a 3GPP TS 23.040 `SMS-DELIVER` PDU using UCS-2 (`TP-DCS = 0x08`), supporting both
     * international numeric senders (`+919876543210`, BCD semi-octets `0x91`/`0x81`) and Indian
     * alphanumeric TRAI headers (`VM-HDFCBK-T`, GSM 7-bit packed `0xD0`).
     */
    fun build3gppDeliverPdu(
        senderAddress: String,
        body: String,
        timestampEpochMillis: Long = 1_765_000_000_000L,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // 1. SMSC info length = 0 (use default SMSC)
        out.write(0x00)
        // 2. First octet: TP-MTI = 00 (SMS-DELIVER), TP-MMS = 1 (no more messages -> bit 2 = 0x04)
        out.write(0x04)

        // 3. Originating Address (TP-OA)
        val trimmedSender = senderAddress.trim()
        val isNumeric = trimmedSender.removePrefix("+").all { it.isDigit() } &&
            trimmedSender.removePrefix("+").isNotEmpty()
        if (isNumeric) {
            val hasPlus = trimmedSender.startsWith("+")
            val digits = trimmedSender.removePrefix("+")
            out.write(digits.length) // Address-Length in semi-octets (digits)
            out.write(if (hasPlus) 0x91 else 0x81) // Type-of-Address
            out.write(encodeBcdDigits(digits))
        } else {
            val septets = trimmedSender.map { gsm7BitCodeForAscii(it) }
            val packedOa = packGsm7BitSeptets(septets)
            val semiOctetCount = (septets.size * 7 + 3) / 4
            out.write(semiOctetCount)
            out.write(0xD0) // Alphanumeric GSM 7-bit TON
            out.write(packedOa)
        }

        // 4. TP-PID = 0x00, TP-DCS = 0x08 (UCS-2 uncompressed)
        out.write(0x00)
        out.write(0x08)

        // 5. TP-SCTS (7 bytes BCD UTC timestamp)
        out.write(encodeSctsTimestamp(timestampEpochMillis))

        // 6. TP-UDL & TP-UD (UTF-16BE bytes, max 140 bytes per single segment)
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_16BE)
        val clamped = if (bodyBytes.size <= 140) bodyBytes else bodyBytes.copyOf(140)
        out.write(clamped.size)
        out.write(clamped)

        return out.toByteArray()
    }

    private fun encodeBcdDigits(digits: String): ByteArray {
        val padded = if (digits.length % 2 == 0) digits else "${digits}F"
        val bytes = ByteArray(padded.length / 2)
        for (i in bytes.indices) {
            val low = Character.digit(padded[i * 2], 16)
            val high = if (padded[i * 2 + 1] == 'F') 0x0F else Character.digit(padded[i * 2 + 1], 16)
            bytes[i] = ((high shl 4) or (low and 0x0F)).toByte()
        }
        return bytes
    }

    private fun gsm7BitCodeForAscii(ch: Char): Int = when (ch) {
        '@' -> 0x00
        '$' -> 0x02
        '_' -> 0x11
        in ' '..'~' -> ch.code
        else -> '?'.code
    }

    private fun packGsm7BitSeptets(septets: List<Int>): ByteArray {
        if (septets.isEmpty()) return ByteArray(0)
        val totalBits = septets.size * 7
        val out = ByteArray((totalBits + 7) / 8)
        var bitPos = 0
        for (septet in septets) {
            val value = septet and 0x7F
            for (b in 0 until 7) {
                if ((value and (1 shl b)) != 0) {
                    out[bitPos / 8] = (out[bitPos / 8].toInt() or (1 shl (bitPos % 8))).toByte()
                }
                bitPos++
            }
        }
        return out
    }

    private fun encodeSctsTimestamp(epochMillis: Long): ByteArray {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = epochMillis
        }
        val fields = intArrayOf(
            cal.get(Calendar.YEAR) % 100,
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND),
            0, // UTC timezone offset in quarters of an hour
        )
        return ByteArray(7) { idx ->
            val v = fields[idx]
            val tens = (v / 10) and 0x0F
            val ones = (v % 10) and 0x0F
            ((ones shl 4) or tens).toByte()
        }
    }
}

data class ParsedMmsNotificationInd(
    val transactionId: String,
    val contentLocation: String,
    val fromAddress: String,
    val subject: String?,
    val messageSizeBytes: Long,
    val expirySeconds: Long,
)

/**
 * OMA-TS-MMS_ENC binary codec for `m-notification-ind` (`0x82`) WAP Push payloads.
 */
object WapPushNotificationParser {

    const val MESSAGE_TYPE_NOTIFICATION_IND = 0x82
    const val MESSAGE_TYPE_RETRIEVE_CONF = 0x84

    private const val HEADER_CONTENT_LOCATION = 0x83
    private const val HEADER_EXPIRY = 0x88
    private const val HEADER_FROM = 0x89
    private const val HEADER_MESSAGE_CLASS = 0x8A
    private const val HEADER_MESSAGE_TYPE = 0x8C
    private const val HEADER_MMS_VERSION = 0x8D
    private const val HEADER_MESSAGE_SIZE = 0x8E
    private const val HEADER_SUBJECT = 0x96
    private const val HEADER_TRANSACTION_ID = 0x98

    private const val ADDRESS_PRESENT_TOKEN = 0x80
    private const val RELATIVE_EXPIRY_TOKEN = 0x81

    fun parseNotificationInd(rawPdu: ByteArray): ParsedMmsNotificationInd {
        require(rawPdu.isNotEmpty()) { "Empty WAP Push MMS PDU" }
        var pos = 0
        var messageType = -1
        var transactionId = ""
        var contentLocation = ""
        var fromAddress = ""
        var subject: String? = null
        var messageSize = 0L
        var expirySeconds = 86_400L

        while (pos < rawPdu.size) {
            val header = rawPdu[pos].toInt() and 0xFF
            pos++
            when (header) {
                HEADER_MESSAGE_TYPE -> {
                    if (pos < rawPdu.size) {
                        messageType = rawPdu[pos].toInt() and 0xFF
                        pos++
                    }
                }
                HEADER_MMS_VERSION, HEADER_MESSAGE_CLASS -> {
                    if (pos < rawPdu.size) {
                        val b = rawPdu[pos].toInt() and 0xFF
                        if ((b and 0x80) != 0) {
                            pos++
                        } else {
                            val (_, nextPos) = readNullTerminatedString(rawPdu, pos)
                            pos = nextPos
                        }
                    }
                }
                HEADER_TRANSACTION_ID -> {
                    val (value, nextPos) = readNullTerminatedString(rawPdu, pos)
                    transactionId = value
                    pos = nextPos
                }
                HEADER_CONTENT_LOCATION -> {
                    val (value, nextPos) = readNullTerminatedString(rawPdu, pos)
                    contentLocation = value
                    pos = nextPos
                }
                HEADER_SUBJECT -> {
                    val (value, nextPos) = readEncodedStringValue(rawPdu, pos)
                    subject = value.takeIf { it.isNotBlank() }
                    pos = nextPos
                }
                HEADER_FROM -> {
                    val (len, afterLen) = readValueLength(rawPdu, pos)
                    val end = (afterLen + len).coerceAtMost(rawPdu.size)
                    if (afterLen < end) {
                        val token = rawPdu[afterLen].toInt() and 0xFF
                        if (token == ADDRESS_PRESENT_TOKEN && afterLen + 1 < end) {
                            val (addr, _) = readEncodedStringValue(rawPdu, afterLen + 1, end)
                            fromAddress = addr.substringBefore("/TYPE=").trim()
                        }
                    }
                    pos = end
                }
                HEADER_MESSAGE_SIZE -> {
                    val (value, nextPos) = readLongInteger(rawPdu, pos)
                    messageSize = value
                    pos = nextPos
                }
                HEADER_EXPIRY -> {
                    val (len, afterLen) = readValueLength(rawPdu, pos)
                    val end = (afterLen + len).coerceAtMost(rawPdu.size)
                    if (afterLen + 1 < end) {
                        val (value, _) = readLongInteger(rawPdu, afterLen + 1)
                        expirySeconds = value
                    }
                    pos = end
                }
                else -> {
                    // Skip unknown header value safely; stop if out of well-known OMA header range
                    if (header < 0x80) {
                        break
                    }
                    if (pos < rawPdu.size) {
                        val peek = rawPdu[pos].toInt() and 0xFF
                        pos = if (peek <= 31) {
                            val (len, afterLen) = readValueLength(rawPdu, pos)
                            (afterLen + len).coerceAtMost(rawPdu.size)
                        } else if ((peek and 0x80) != 0) {
                            pos + 1
                        } else {
                            readNullTerminatedString(rawPdu, pos).second
                        }
                    }
                }
            }
        }

        require(messageType == MESSAGE_TYPE_NOTIFICATION_IND) {
            "Expected MMS m-notification-ind (0x82), received 0x${messageType.toString(16)}"
        }
        require(contentLocation.isNotBlank()) {
            "MMS NotificationInd missing X-Mms-Content-Location"
        }

        return ParsedMmsNotificationInd(
            transactionId = transactionId.ifBlank { "tx-${contentLocation.hashCode()}" },
            contentLocation = contentLocation,
            fromAddress = fromAddress.ifBlank { "Unknown" },
            subject = subject,
            messageSizeBytes = messageSize.coerceAtLeast(0L),
            expirySeconds = expirySeconds,
        )
    }

    fun encodeNotificationInd(
        transactionId: String,
        contentLocation: String,
        fromAddress: String,
        messageSizeBytes: Long,
        subject: String? = null,
        expirySeconds: Long = 86_400L,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // X-Mms-Message-Type: m-notification-ind (0x82)
        out.write(HEADER_MESSAGE_TYPE)
        out.write(MESSAGE_TYPE_NOTIFICATION_IND)

        // X-Mms-Transaction-Id
        out.write(HEADER_TRANSACTION_ID)
        out.write(transactionId.toByteArray(StandardCharsets.US_ASCII))
        out.write(0x00)

        // X-Mms-MMS-Version: 1.2 (0x92)
        out.write(HEADER_MMS_VERSION)
        out.write(0x92)

        // From: Value-length (Address-present-token Encoded-string-value)
        val fromBytes = "$fromAddress/TYPE=PLMN".toByteArray(StandardCharsets.UTF_8)
        val fromField = ByteArrayOutputStream().apply {
            write(ADDRESS_PRESENT_TOKEN)
            write(fromBytes)
            write(0x00)
        }.toByteArray()
        out.write(HEADER_FROM)
        writeValueLength(out, fromField.size)
        out.write(fromField)

        // Subject (optional UTF-8 encoded string)
        if (!subject.isNullOrBlank()) {
            val subjBytes = subject.toByteArray(StandardCharsets.UTF_8)
            out.write(HEADER_SUBJECT)
            writeValueLength(out, subjBytes.size + 2)
            out.write(0xEA) // UTF-8 MIBenum 106 | 0x80
            out.write(subjBytes)
            out.write(0x00)
        }

        // X-Mms-Message-Class: Personal (0x80)
        out.write(HEADER_MESSAGE_CLASS)
        out.write(0x80)

        // X-Mms-Message-Size: Long-integer
        out.write(HEADER_MESSAGE_SIZE)
        writeLongInteger(out, messageSizeBytes)

        // X-Mms-Expiry: Value-length (Relative-token Delta-seconds-value)
        val expiryField = ByteArrayOutputStream().apply {
            write(RELATIVE_EXPIRY_TOKEN)
            writeLongInteger(this, expirySeconds)
        }.toByteArray()
        out.write(HEADER_EXPIRY)
        writeValueLength(out, expiryField.size)
        out.write(expiryField)

        // X-Mms-Content-Location
        out.write(HEADER_CONTENT_LOCATION)
        out.write(contentLocation.toByteArray(StandardCharsets.US_ASCII))
        out.write(0x00)

        return out.toByteArray()
    }

    private fun readNullTerminatedString(
        bytes: ByteArray,
        start: Int,
        limit: Int = bytes.size,
    ): Pair<String, Int> {
        var end = start
        while (end < limit && bytes[end].toInt() != 0) {
            end++
        }
        val str = String(bytes, start, (end - start).coerceAtLeast(0), StandardCharsets.UTF_8)
        val next = if (end < limit && bytes[end].toInt() == 0) end + 1 else end
        return str to next
    }

    private fun readEncodedStringValue(
        bytes: ByteArray,
        start: Int,
        limit: Int = bytes.size,
    ): Pair<String, Int> {
        if (start >= limit) return "" to start
        val first = bytes[start].toInt() and 0xFF
        return if (first <= 31) {
            val (len, afterLen) = readValueLength(bytes, start)
            val fieldEnd = (afterLen + len).coerceAtMost(limit)
            if (afterLen < fieldEnd && (bytes[afterLen].toInt() and 0x80) != 0) {
                val (str, _) = readNullTerminatedString(bytes, afterLen + 1, fieldEnd)
                str to fieldEnd
            } else {
                val (str, _) = readNullTerminatedString(bytes, afterLen, fieldEnd)
                str to fieldEnd
            }
        } else {
            readNullTerminatedString(bytes, start, limit)
        }
    }

    private fun readValueLength(bytes: ByteArray, start: Int): Pair<Int, Int> {
        if (start >= bytes.size) return 0 to start
        val first = bytes[start].toInt() and 0xFF
        return if (first < 31) {
            first to (start + 1)
        } else if (first == 31) {
            var result = 0
            var idx = start + 1
            while (idx < bytes.size) {
                val b = bytes[idx].toInt() and 0xFF
                result = (result shl 7) or (b and 0x7F)
                idx++
                if ((b and 0x80) == 0) break
            }
            result to idx
        } else {
            0 to start
        }
    }

    private fun readLongInteger(bytes: ByteArray, start: Int): Pair<Long, Int> {
        if (start >= bytes.size) return 0L to start
        val len = (bytes[start].toInt() and 0xFF).coerceIn(0, 8)
        var value = 0L
        val end = (start + 1 + len).coerceAtMost(bytes.size)
        for (i in (start + 1) until end) {
            value = (value shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        return value to end
    }

    private fun writeValueLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 31) {
            out.write(length)
        } else {
            out.write(31)
            val septets = mutableListOf<Int>()
            var rem = length
            do {
                septets.add(rem and 0x7F)
                rem = rem ushr 7
            } while (rem > 0)
            for (i in septets.indices.reversed()) {
                val continuation = if (i > 0) 0x80 else 0x00
                out.write(septets[i] or continuation)
            }
        }
    }

    private fun writeLongInteger(out: ByteArrayOutputStream, value: Long) {
        val normalized = value.coerceAtLeast(0L)
        val tmp = mutableListOf<Int>()
        var rem = normalized
        do {
            tmp.add((rem and 0xFFL).toInt())
            rem = rem ushr 8
        } while (rem > 0L)
        out.write(tmp.size)
        for (i in tmp.indices.reversed()) {
            out.write(tmp[i])
        }
    }
}
