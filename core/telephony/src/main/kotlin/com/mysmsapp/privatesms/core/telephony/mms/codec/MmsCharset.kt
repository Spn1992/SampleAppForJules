package com.mysmsapp.privatesms.core.telephony.mms.codec

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Clean-room IANA MIBenum character set registry per WAP-230-WSP Appendix A Table 42
 * and IANA Character Sets assignments.
 *
 * Supports UTF-8 and UTF-16 encoding/decoding for Devanagari (Hindi/Marathi), Tamil,
 * Telugu, Bengali, Gujarati, Kannada, Malayalam, Gurmukhi, Odia, ASCII, and Latin-1.
 */
enum class MmsCharset(
    val mibEnum: Int,
    val mimeName: String,
    val jvmCharset: Charset,
) {
    ANY(mibEnum = 0, mimeName = "*", jvmCharset = StandardCharsets.UTF_8),
    US_ASCII(mibEnum = 3, mimeName = "us-ascii", jvmCharset = StandardCharsets.US_ASCII),
    ISO_8859_1(mibEnum = 4, mimeName = "iso-8859-1", jvmCharset = StandardCharsets.ISO_8859_1),
    UTF_8(mibEnum = 106, mimeName = "utf-8", jvmCharset = StandardCharsets.UTF_8),
    UTF_16BE(mibEnum = 1013, mimeName = "utf-16be", jvmCharset = StandardCharsets.UTF_16BE),
    UTF_16LE(mibEnum = 1014, mimeName = "utf-16le", jvmCharset = StandardCharsets.UTF_16LE),
    UTF_16(mibEnum = 1015, mimeName = "utf-16", jvmCharset = StandardCharsets.UTF_16),
    ;

    companion object {
        const val MIB_US_ASCII: Int = 3
        const val MIB_ISO_8859_1: Int = 4
        const val MIB_UTF_8: Int = 106
        const val MIB_UTF_16BE: Int = 1013
        const val MIB_UTF_16LE: Int = 1014
        const val MIB_UTF_16: Int = 1015

        private val byMib: Map<Int, MmsCharset> = entries.associateBy { it.mibEnum }

        fun fromMibEnum(mibEnum: Int): MmsCharset? = byMib[mibEnum]

        fun resolveJvmCharset(mibEnum: Int): Charset = byMib[mibEnum]?.jvmCharset ?: StandardCharsets.UTF_8

        fun encodeText(
            text: String,
            mibEnum: Int,
        ): ByteArray =
            when (mibEnum) {
                MIB_UTF_16 -> {
                    // Explicit big-endian BOM (0xFE 0xFF) + UTF-16BE code units per RFC 2781 / WAP-230
                    if (text.isEmpty()) {
                        ByteArray(0)
                    } else {
                        val utf16Be = text.toByteArray(StandardCharsets.UTF_16BE)
                        ByteArray(2 + utf16Be.size).also { out ->
                            out[0] = 0xFE.toByte()
                            out[1] = 0xFF.toByte()
                            utf16Be.copyInto(out, destinationOffset = 2)
                        }
                    }
                }
                MIB_UTF_16BE -> text.toByteArray(StandardCharsets.UTF_16BE)
                MIB_UTF_16LE -> text.toByteArray(StandardCharsets.UTF_16LE)
                else -> text.toByteArray(resolveJvmCharset(mibEnum))
            }

        fun decodeText(
            rawBytes: ByteArray,
            mibEnum: Int,
        ): String {
            if (rawBytes.isEmpty()) return ""
            return when (mibEnum) {
                MIB_UTF_16 -> {
                    val trimmed = stripTrailingUtf16NullCodeUnit(rawBytes)
                    if (trimmed.isEmpty()) {
                        ""
                    } else if (trimmed.size >= 2 &&
                        (trimmed[0].toInt() and 0xFF) == 0xFF &&
                        (trimmed[1].toInt() and 0xFF) == 0xFE
                    ) {
                        String(trimmed, 2, trimmed.size - 2, StandardCharsets.UTF_16LE)
                    } else if (trimmed.size >= 2 &&
                        (trimmed[0].toInt() and 0xFF) == 0xFE &&
                        (trimmed[1].toInt() and 0xFF) == 0xFF
                    ) {
                        String(trimmed, 2, trimmed.size - 2, StandardCharsets.UTF_16BE)
                    } else {
                        String(trimmed, StandardCharsets.UTF_16BE)
                    }
                }
                MIB_UTF_16BE -> {
                    val trimmed = stripTrailingUtf16NullCodeUnit(rawBytes)
                    String(trimmed, StandardCharsets.UTF_16BE)
                }
                MIB_UTF_16LE -> {
                    val trimmed = stripTrailingUtf16NullCodeUnit(rawBytes)
                    String(trimmed, StandardCharsets.UTF_16LE)
                }
                else -> {
                    val end = if (rawBytes.last() == 0.toByte()) rawBytes.size - 1 else rawBytes.size
                    String(rawBytes, 0, end, resolveJvmCharset(mibEnum))
                }
            }
        }

        private fun stripTrailingUtf16NullCodeUnit(bytes: ByteArray): ByteArray {
            var end = bytes.size
            if (end >= 2 && bytes[end - 2] == 0.toByte() && bytes[end - 1] == 0.toByte()) {
                end -= 2
            } else if (end >= 1 && bytes[end - 1] == 0.toByte() && end % 2 == 1) {
                // Tolerate single trailing NUL terminator appended by WAP-230 Text-string encoders
                end -= 1
            }
            return if (end == bytes.size) bytes else bytes.copyOf(end)
        }
    }
}

/**
 * Immutable representation of a WAP-209 `Encoded-string-value` (text + IANA MIBenum charset).
 */
data class MmsEncodedText(
    val text: String,
    val charsetMibEnum: Int = MmsCharset.MIB_UTF_8,
) {
    val isAsciiOnly: Boolean
        get() =
            charsetMibEnum == MmsCharset.MIB_US_ASCII &&
                text.all { ch -> ch.code in 0x20..0x7E }

    companion object {
        fun utf8(text: String): MmsEncodedText = MmsEncodedText(text, MmsCharset.MIB_UTF_8)

        fun utf16(text: String): MmsEncodedText = MmsEncodedText(text, MmsCharset.MIB_UTF_16)

        fun ascii(text: String): MmsEncodedText = MmsEncodedText(text, MmsCharset.MIB_US_ASCII)
    }
}
