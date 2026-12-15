package com.mysmsapp.privatesms.core.telephony.mms.codec

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Strict bounds enforced by the clean-room MMS PDU decoder before any heap allocation.
 * Protects the app process against hostile `WAP_PUSH_DELIVER` or carrier payloads
 * attempting length-bomb OOMs, infinite `Uintvar` continuation loops, or part floods.
 */
data class MmsDecoderLimits(
    val maxPduBytes: Int = DEFAULT_MAX_PDU_BYTES,
    val maxHeaderBytes: Int = DEFAULT_MAX_HEADER_BYTES,
    val maxParts: Int = DEFAULT_MAX_PARTS,
    val maxPartHeaderBytes: Int = DEFAULT_MAX_PART_HEADER_BYTES,
    val maxStringBytes: Int = DEFAULT_MAX_STRING_BYTES,
    val maxUintvarOctets: Int = DEFAULT_MAX_UINTVAR_OCTETS,
) {
    init {
        require(maxPduBytes > 0) { "maxPduBytes must be positive" }
        require(maxHeaderBytes > 0) { "maxHeaderBytes must be positive" }
        require(maxParts > 0) { "maxParts must be positive" }
        require(maxPartHeaderBytes > 0) { "maxPartHeaderBytes must be positive" }
        require(maxStringBytes > 0) { "maxStringBytes must be positive" }
        require(maxUintvarOctets in 1..5) { "maxUintvarOctets must be between 1 and 5" }
    }

    companion object {
        const val DEFAULT_MAX_PDU_BYTES: Int = 4 * 1024 * 1024 // 4 MiB hard ceiling
        const val DEFAULT_MAX_HEADER_BYTES: Int = 64 * 1024 // 64 KiB
        const val DEFAULT_MAX_PARTS: Int = 64
        const val DEFAULT_MAX_PART_HEADER_BYTES: Int = 16 * 1024 // 16 KiB
        const val DEFAULT_MAX_STRING_BYTES: Int = 32 * 1024 // 32 KiB
        const val DEFAULT_MAX_UINTVAR_OCTETS: Int = 5
    }
}

enum class MmsDecodeFailureReason {
    EMPTY_PAYLOAD,
    PAYLOAD_EXCEEDS_MAX_BYTES,
    TRUNCATED_INPUT,
    MALFORMED_UINTVAR,
    MALFORMED_INTEGER,
    VALUE_EXCEEDS_CAP,
    STRING_EXCEEDS_MAX_BYTES,
    UNTERMINATED_STRING,
    HEADER_EXCEEDS_MAX_BYTES,
    UNSUPPORTED_OR_MISSING_MESSAGE_TYPE,
    MISSING_REQUIRED_HEADER,
    INVALID_CONTENT_TYPE,
    PART_COUNT_EXCEEDS_LIMIT,
    PART_BOUNDS_EXCEED_PAYLOAD,
    CORRUPT_HEADER_VALUE,
}

/**
 * Internal protocol decoding failure.
 * [safeDiagnostic] contains strictly static protocol tokens (never PII, phone numbers, or payload bytes).
 */
class MmsCodecException(
    val reason: MmsDecodeFailureReason,
    val safeDiagnostic: String,
) : Exception(safeDiagnostic)

/**
 * Bounded zero-copy binary cursor implementing `WAP-230-WSP` Section 8.4 wire primitives.
 */
internal class BoundedWspReader(
    private val buffer: ByteArray,
    private val startOffset: Int = 0,
    private val endExclusive: Int = buffer.size,
    val limits: MmsDecoderLimits = MmsDecoderLimits(),
) {
    var position: Int = startOffset
        private set

    val remaining: Int
        get() = endExclusive - position

    val hasRemaining: Boolean
        get() = position < endExclusive

    val bytesReadFromSlice: Int
        get() = position - startOffset

    fun peekUnsignedByte(): Int {
        if (position >= endExclusive) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Unexpected end of PDU buffer while peeking octet",
            )
        }
        return buffer[position].toInt() and 0xFF
    }

    fun readUnsignedByte(): Int {
        val value = peekUnsignedByte()
        position++
        return value
    }

    fun skip(byteCount: Int) {
        if (byteCount < 0 || byteCount > remaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Cannot advance past bounded WSP window",
            )
        }
        position += byteCount
    }

    /**
     * Creates a sub-reader confined to the next [byteCount] octets and advances this cursor past them.
     * Verifies [byteCount] against [remaining] and [capBytes] before creating the slice.
     */
    fun readBoundedSlice(
        byteCount: Int,
        capBytes: Int = limits.maxPduBytes,
        capReason: MmsDecodeFailureReason = MmsDecodeFailureReason.VALUE_EXCEEDS_CAP,
    ): BoundedWspReader {
        if (byteCount < 0) {
            throw MmsCodecException(MmsDecodeFailureReason.CORRUPT_HEADER_VALUE, "Negative slice length")
        }
        if (byteCount > capBytes) {
            throw MmsCodecException(capReason, "Declared WSP length exceeds configured cap")
        }
        if (byteCount > remaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Declared WSP length exceeds remaining payload bytes",
            )
        }
        val sliceStart = position
        val sliceEnd = position + byteCount
        position = sliceEnd
        return BoundedWspReader(
            buffer = buffer,
            startOffset = sliceStart,
            endExclusive = sliceEnd,
            limits = limits,
        )
    }

    /**
     * Copies [byteCount] bytes only after proving `0 <= byteCount <= remaining` and `byteCount <= capBytes`.
     */
    fun readBoundedBytes(
        byteCount: Int,
        capBytes: Int = limits.maxPduBytes,
        capReason: MmsDecodeFailureReason = MmsDecodeFailureReason.PART_BOUNDS_EXCEED_PAYLOAD,
    ): ByteArray {
        if (byteCount < 0) {
            throw MmsCodecException(MmsDecodeFailureReason.CORRUPT_HEADER_VALUE, "Negative byte block length")
        }
        if (byteCount > capBytes) {
            throw MmsCodecException(capReason, "Declared byte block exceeds configured cap")
        }
        if (byteCount > remaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Declared byte block exceeds remaining payload bytes",
            )
        }
        if (byteCount == 0) return ByteArray(0)
        val out = buffer.copyOfRange(position, position + byteCount)
        position += byteCount
        return out
    }

    fun readRemainingBytes(): ByteArray = readBoundedBytes(remaining)

    /**
     * Reads a `WAP-230` `Short-integer` (`OCTET` with MSB = 1, returning low 7 bits `0..127`).
     */
    fun readShortInteger(): Int {
        val b = readUnsignedByte()
        if ((b and 0x80) == 0) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MALFORMED_INTEGER,
                "Expected WSP Short-integer with MSB set",
            )
        }
        return b and 0x7F
    }

    /**
     * Reads a `WAP-230` `Long-integer`: `Short-length (1..30)` followed by `Multi-octet-integer`.
     * Rejects `length == 0` or `length > 8` to prevent 64-bit signed overflow.
     */
    fun readLongInteger(): Long {
        val length = readUnsignedByte()
        if (length !in 1..8) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MALFORMED_INTEGER,
                "Invalid WSP Long-integer octet count",
            )
        }
        if (length > remaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Truncated WSP Long-integer octets",
            )
        }
        var acc = 0L
        repeat(length) {
            val b = readUnsignedByte().toLong()
            acc = (acc shl 8) or b
        }
        if (acc < 0L) {
            throw MmsCodecException(
                MmsDecodeFailureReason.MALFORMED_INTEGER,
                "Negative overflow in WSP Long-integer",
            )
        }
        return acc
    }

    /**
     * Reads a `WAP-230` `Integer-value`: either `Short-integer` (`>= 0x80`) or `Long-integer` (`1..30`).
     */
    fun readIntegerValue(): Long {
        val peek = peekUnsignedByte()
        return if ((peek and 0x80) != 0) {
            readShortInteger().toLong()
        } else {
            readLongInteger()
        }
    }

    /**
     * Reads a `WAP-230` `Uintvar-integer` (7-bit big-endian base-128 continuation octets).
     * Strictly capped at [MmsDecoderLimits.maxUintvarOctets] (5 octets) and `Int.MAX_VALUE`.
     */
    fun readUintvar(): Int {
        var result = 0L
        var octetsRead = 0
        while (true) {
            if (octetsRead >= limits.maxUintvarOctets) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.MALFORMED_UINTVAR,
                    "WSP Uintvar exceeded maximum continuation octets",
                )
            }
            val octet = readUnsignedByte()
            octetsRead++
            result = (result shl 7) or (octet and 0x7F).toLong()
            if (result > Int.MAX_VALUE.toLong()) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.MALFORMED_UINTVAR,
                    "WSP Uintvar overflowed 31-bit positive integer range",
                )
            }
            if ((octet and 0x80) == 0) {
                return result.toInt()
            }
        }
    }

    /**
     * Reads a `WAP-230` `Value-length`:
     * - `0..30` (`Short-length`) -> literal length
     * - `31` (`0x1F`, `Length-quote`) -> followed by `Uintvar-integer`
     */
    fun readValueLength(): Int {
        val first = readUnsignedByte()
        return when {
            first in 0..30 -> first
            first == WSP_LENGTH_QUOTE -> readUintvar()
            else -> throw MmsCodecException(
                MmsDecodeFailureReason.CORRUPT_HEADER_VALUE,
                "Invalid WSP Value-length lead octet",
            )
        }
    }

    /**
     * Reads a NUL-terminated `Text-string` or `Quoted-string` with optional `0x7F` / `0x22` lead quote.
     * Also strips a trailing `"` if the carrier gateway wrapped a `Quoted-string` in HTTP-style pairs.
     */
    fun readNullTerminatedAscii(stripDoubleQuote: Boolean = false): String {
        val hadLeadingDoubleQuote = stripDoubleQuote && hasRemaining && peekUnsignedByte() == WSP_DOUBLE_QUOTE
        val raw = readNullTerminatedBytes(stripLeadQuote7f = true, stripLeadQuote22 = stripDoubleQuote)
        val decoded = String(raw, StandardCharsets.ISO_8859_1)
        return if (hadLeadingDoubleQuote && decoded.endsWith('"')) {
            decoded.dropLast(1)
        } else {
            decoded
        }
    }

    /**
     * Reads a NUL-terminated byte sequence bounded by [MmsDecoderLimits.maxStringBytes].
     */
    fun readNullTerminatedBytes(
        stripLeadQuote7f: Boolean = true,
        stripLeadQuote22: Boolean = false,
    ): ByteArray {
        if (!hasRemaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.TRUNCATED_INPUT,
                "Missing WSP string bytes",
            )
        }
        val first = peekUnsignedByte()
        if ((stripLeadQuote7f && first == WSP_QUOTE_OCTET) || (stripLeadQuote22 && first == WSP_DOUBLE_QUOTE)) {
            position++
        }
        val contentStart = position
        var cursor = position
        while (cursor < endExclusive) {
            val len = cursor - contentStart
            if (len > limits.maxStringBytes) {
                throw MmsCodecException(
                    MmsDecodeFailureReason.STRING_EXCEEDS_MAX_BYTES,
                    "WSP string exceeded maxStringBytes cap",
                )
            }
            if (buffer[cursor] == 0.toByte()) {
                val out = buffer.copyOfRange(contentStart, cursor)
                position = cursor + 1
                return out
            }
            cursor++
        }
        throw MmsCodecException(
            MmsDecodeFailureReason.UNTERMINATED_STRING,
            "Missing NUL terminator in WSP string",
        )
    }

    /**
     * Reads a `WAP-209` `Encoded-string-value`:
     * - `Text-string` when the lead octet is `>= 0x20` (`32..127`), OR
     * - `Value-length` (`0..31`) followed by `Char-set` (`Integer-value`) and encoded string bytes.
     */
    fun readEncodedStringValue(): MmsEncodedText {
        val peek = peekUnsignedByte()
        return if (peek in 0..31) {
            val valueLen = readValueLength()
            if (valueLen == 0) {
                return MmsEncodedText("", MmsCharset.MIB_UTF_8)
            }
            val sub =
                readBoundedSlice(
                    byteCount = valueLen,
                    capBytes = limits.maxStringBytes,
                    capReason = MmsDecodeFailureReason.STRING_EXCEEDS_MAX_BYTES,
                )
            if (!sub.hasRemaining) {
                return MmsEncodedText("", MmsCharset.MIB_UTF_8)
            }
            val charsetMib = sub.readIntegerValue().toInt()
            val textBytes = sub.readRemainingBytes()
            val decoded = MmsCharset.decodeText(textBytes, charsetMib)
            MmsEncodedText(text = decoded, charsetMibEnum = charsetMib)
        } else {
            val rawBytes = readNullTerminatedBytes(stripLeadQuote7f = true, stripLeadQuote22 = false)
            // Some carrier gateways send raw UTF-8 without a Value-length + Charset prefix;
            // valid ASCII is a strict subset of UTF-8, so decoding as UTF-8 handles both cleanly.
            val isPureAscii = rawBytes.all { (it.toInt() and 0xFF) in 0x01..0x7F }
            val mib = if (isPureAscii) MmsCharset.MIB_US_ASCII else MmsCharset.MIB_UTF_8
            MmsEncodedText(
                text = String(rawBytes, StandardCharsets.UTF_8),
                charsetMibEnum = mib,
            )
        }
    }

    /**
     * Skips a single unknown WSP header value using the self-framing `WAP-230` Section 8.4.1.2 wire rules:
     * - `0x00..0x1E`: `N` raw octets follow
     * - `0x1F`: `Uintvar` `N` + `N` raw octets follow
     * - `0x20..0x7F`: NUL-terminated string (including `0x7F` quote prefix)
     * - `0x80..0xFF`: 1-byte `Short-integer`
     */
    fun skipSelfFramingWspValue() {
        val lead = peekUnsignedByte()
        when {
            lead in 0..30 -> {
                position++
                skip(lead)
            }
            lead == WSP_LENGTH_QUOTE -> {
                position++
                val len = readUintvar()
                if (len > limits.maxHeaderBytes) {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
                        "Extension WSP header exceeded maxHeaderBytes",
                    )
                }
                skip(len)
            }
            lead in 0x20..0x7F -> {
                readNullTerminatedBytes(stripLeadQuote7f = true, stripLeadQuote22 = false)
            }
            else -> {
                position++
            }
        }
    }

    companion object {
        const val WSP_LENGTH_QUOTE: Int = 31 // 0x1F
        const val WSP_QUOTE_OCTET: Int = 0x7F
        const val WSP_DOUBLE_QUOTE: Int = 0x22
    }
}

/**
 * Clean-room binary writer for `WAP-230-WSP` and `WAP-209` MMS PDUs.
 */
internal class WspByteWriter(
    initialCapacity: Int = 256,
) {
    private val out = ByteArrayOutputStream(initialCapacity)

    val size: Int
        get() = out.size()

    fun toByteArray(): ByteArray = out.toByteArray()

    fun writeOctet(octet: Int) {
        out.write(octet and 0xFF)
    }

    fun writeBytes(bytes: ByteArray) {
        if (bytes.isNotEmpty()) {
            out.write(bytes, 0, bytes.size)
        }
    }

    fun writeShortInteger(value: Int) {
        require(value in 0..127) { "WSP Short-integer out of 0..127 range: $value" }
        writeOctet((value and 0x7F) or 0x80)
    }

    fun writeLongInteger(value: Long) {
        require(value >= 0L) { "WSP Long-integer must be non-negative: $value" }
        val temp = ByteArray(8)
        var v = value
        var count = 0
        do {
            temp[7 - count] = (v and 0xFFL).toByte()
            v = v ushr 8
            count++
        } while (v != 0L && count < 8)
        writeOctet(count)
        out.write(temp, 8 - count, count)
    }

    fun writeIntegerValue(value: Int) {
        if (value in 0..127) {
            writeShortInteger(value)
        } else {
            writeLongInteger(value.toLong())
        }
    }

    fun writeUintvar(value: Int) {
        require(value >= 0) { "WSP Uintvar must be non-negative: $value" }
        val groups = IntArray(5)
        var v = value
        var count = 0
        do {
            groups[count++] = v and 0x7F
            v = v ushr 7
        } while (v != 0)
        for (i in (count - 1) downTo 1) {
            writeOctet(groups[i] or 0x80)
        }
        writeOctet(groups[0])
    }

    fun writeValueLength(length: Int) {
        require(length >= 0) { "WSP Value-length must be non-negative: $length" }
        if (length <= 30) {
            writeOctet(length)
        } else {
            writeOctet(BoundedWspReader.WSP_LENGTH_QUOTE)
            writeUintvar(length)
        }
    }

    /**
     * Writes a NUL-terminated `Text-string` (`WAP-230` Section 8.4.2.1), emitting `0x7F` quote
     * if the first byte has MSB set (`>= 0x80`).
     */
    fun writeTextString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.ISO_8859_1)
        require(bytes.none { it == 0.toByte() }) { "WSP Text-string cannot embed NUL bytes" }
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0x80) != 0) {
            writeOctet(BoundedWspReader.WSP_QUOTE_OCTET)
        }
        writeBytes(bytes)
        writeOctet(0x00)
    }

    /**
     * Writes a NUL-terminated `Token-text` (`WAP-230` Section 8.4.2.1).
     */
    fun writeTokenText(token: String) {
        val bytes = token.toByteArray(StandardCharsets.US_ASCII)
        require(bytes.isNotEmpty() && bytes.none { it == 0.toByte() }) {
            "WSP Token-text must be non-empty US-ASCII without NUL"
        }
        writeBytes(bytes)
        writeOctet(0x00)
    }

    /**
     * Writes a `Quoted-string` (`0x22` lead byte + text + `0x00`, `WAP-230` Section 8.4.2.1).
     */
    fun writeQuotedString(value: String) {
        val raw = value.removeSurrounding("\"")
        val bytes = raw.toByteArray(StandardCharsets.ISO_8859_1)
        require(bytes.none { it == 0.toByte() }) { "WSP Quoted-string cannot embed NUL bytes" }
        writeOctet(BoundedWspReader.WSP_DOUBLE_QUOTE)
        writeBytes(bytes)
        writeOctet(0x00)
    }

    /**
     * Writes a `WAP-209` `Encoded-string-value`:
     * - Emits compact `Text-string` only when explicitly tagged `US_ASCII` and strictly printable ASCII.
     * - Otherwise emits `Value-length` + `Char-set` (`Short-integer` for UTF-8 `106` -> `0xEA`,
     *   `Long-integer` for UTF-16 `1015` -> `0x02 0x03 0xF7`) + encoded text + NUL terminator.
     */
    fun writeEncodedStringValue(encoded: MmsEncodedText) {
        if (encoded.isAsciiOnly && encoded.text.isNotEmpty()) {
            writeTextString(encoded.text)
            return
        }
        val inner = WspByteWriter(encoded.text.length * 2 + 8)
        inner.writeIntegerValue(encoded.charsetMibEnum)
        val textBytes = MmsCharset.encodeText(encoded.text, encoded.charsetMibEnum)
        inner.writeBytes(textBytes)
        when (encoded.charsetMibEnum) {
            MmsCharset.MIB_UTF_16,
            MmsCharset.MIB_UTF_16BE,
            MmsCharset.MIB_UTF_16LE,
            -> {
                inner.writeOctet(0x00)
                inner.writeOctet(0x00)
            }
            else -> inner.writeOctet(0x00)
        }
        val payload = inner.toByteArray()
        writeValueLength(payload.size)
        writeBytes(payload)
    }
}
