package com.mysmsapp.privatesms.core.telephony.mms.codec

import java.util.Locale

/**
 * Parsed `WAP-230-WSP` `Content-Type` value and typed/extension parameters.
 */
data class WspContentType(
    val mimeType: String,
    val charsetMibEnum: Int? = null,
    val typeParam: String? = null,
    val startParam: String? = null,
    val startInfoParam: String? = null,
    val nameParam: String? = null,
    val filenameParam: String? = null,
    val extraParameters: Map<String, String> = emptyMap(),
) {
    val normalizedMimeType: String
        get() = mimeType.lowercase(Locale.ROOT)
}

/**
 * Clean-room encoder/decoder for `WAP-230-WSP` Section 8.4.2.24 `Content-type-value`
 * and Appendix A Tables 38 (Well-Known Parameter Assignments) & 40 (Well-Known Content Types).
 */
internal object WspContentTypeCodec {
    // WAP-230 Appendix A Table 40 well-known content-type numbers (0x00..0x4E)
    private val wellKnownCodeToMime: Map<Int, String> =
        mapOf(
            0x00 to "*/*",
            0x01 to "text/*",
            0x02 to "text/html",
            0x03 to "text/plain",
            0x04 to "text/x-hdml",
            0x05 to "text/x-ttml",
            0x06 to "text/x-vcalendar",
            0x07 to "text/x-vcard",
            0x08 to "text/vnd.wap.wml",
            0x1C to "image/*",
            0x1D to "image/gif",
            0x1E to "image/jpeg",
            0x1F to "image/tiff",
            0x20 to "image/png",
            0x21 to "image/vnd.wap.wbmp",
            0x22 to "application/vnd.wap.multipart.*",
            0x23 to "application/vnd.wap.multipart.mixed",
            0x24 to "application/vnd.wap.multipart.form-data",
            0x25 to "application/vnd.wap.multipart.byteranges",
            0x26 to "application/vnd.wap.multipart.alternative",
            0x2E to "application/octet-stream",
            0x33 to "application/vnd.wap.multipart.related",
        )

    private val multipartMimeToCode: Map<String, Int> =
        mapOf(
            "application/vnd.wap.multipart.related" to 0x33,
            "application/vnd.wap.multipart.mixed" to 0x23,
            "application/vnd.wap.multipart.alternative" to 0x26,
        )

    // WAP-230 Appendix A Table 38 well-known parameter tokens
    private const val PARAM_Q: Int = 0x00
    private const val PARAM_CHARSET: Int = 0x01
    private const val PARAM_LEVEL: Int = 0x02
    private const val PARAM_TYPE_INTEGER: Int = 0x03
    private const val PARAM_NAME_DEPRECATED: Int = 0x05
    private const val PARAM_FILENAME_DEPRECATED: Int = 0x06
    private const val PARAM_TYPE_REL: Int = 0x09
    private const val PARAM_START_DEPRECATED: Int = 0x0A
    private const val PARAM_START_INFO_DEPRECATED: Int = 0x0B
    private const val PARAM_DOMAIN: Int = 0x0D
    private const val PARAM_MAX_AGE: Int = 0x0E
    private const val PARAM_PATH: Int = 0x0F
    private const val PARAM_SEC: Int = 0x11
    private const val PARAM_NAME: Int = 0x17
    private const val PARAM_FILENAME: Int = 0x18
    private const val PARAM_START: Int = 0x19
    private const val PARAM_START_INFO: Int = 0x1A

    const val MIME_MULTIPART_RELATED: String = "application/vnd.wap.multipart.related"
    const val MIME_MULTIPART_MIXED: String = "application/vnd.wap.multipart.mixed"
    const val MIME_SMIL: String = "application/smil"

    fun encode(
        writer: WspByteWriter,
        contentType: WspContentType,
    ) {
        val normalized = contentType.normalizedMimeType
        val hasParams =
            contentType.charsetMibEnum != null ||
                contentType.typeParam != null ||
                contentType.startParam != null ||
                contentType.startInfoParam != null ||
                contentType.nameParam != null ||
                contentType.filenameParam != null ||
                contentType.extraParameters.isNotEmpty()

        val wellKnownMultipart = multipartMimeToCode[normalized]
        if (!hasParams) {
            if (wellKnownMultipart != null) {
                writer.writeShortInteger(wellKnownMultipart)
            } else {
                writer.writeTextString(normalized)
            }
            return
        }

        // Content-general-form = Value-length Media-type
        val inner = WspByteWriter(64)
        if (wellKnownMultipart != null) {
            inner.writeShortInteger(wellKnownMultipart)
        } else {
            val wellKnownSimple =
                wellKnownCodeToMime.entries
                    .firstOrNull { it.value == normalized }
                    ?.key
            if (wellKnownSimple != null) {
                inner.writeShortInteger(wellKnownSimple)
            } else {
                inner.writeTextString(normalized)
            }
        }

        contentType.typeParam?.let { typeVal ->
            inner.writeShortInteger(PARAM_TYPE_REL)
            inner.writeTextString(typeVal)
        }
        contentType.startParam?.let { startVal ->
            inner.writeShortInteger(PARAM_START_DEPRECATED)
            inner.writeTextString(startVal)
        }
        contentType.startInfoParam?.let { startInfoVal ->
            inner.writeShortInteger(PARAM_START_INFO_DEPRECATED)
            inner.writeTextString(startInfoVal)
        }
        contentType.charsetMibEnum?.let { charsetMib ->
            inner.writeShortInteger(PARAM_CHARSET)
            inner.writeIntegerValue(charsetMib)
        }
        contentType.nameParam?.let { nameVal ->
            inner.writeShortInteger(PARAM_NAME_DEPRECATED)
            inner.writeTextString(nameVal)
        }
        contentType.filenameParam?.let { filenameVal ->
            inner.writeShortInteger(PARAM_FILENAME_DEPRECATED)
            inner.writeTextString(filenameVal)
        }
        for ((k, v) in contentType.extraParameters) {
            inner.writeTokenText(k)
            inner.writeTextString(v)
        }

        val payload = inner.toByteArray()
        writer.writeValueLength(payload.size)
        writer.writeBytes(payload)
    }

    fun decode(reader: BoundedWspReader): WspContentType {
        if (!reader.hasRemaining) {
            throw MmsCodecException(
                MmsDecodeFailureReason.INVALID_CONTENT_TYPE,
                "Missing WSP Content-Type bytes",
            )
        }
        val lead = reader.peekUnsignedByte()
        return when {
            lead in 0..31 -> {
                // Content-general-form: Value-length Media-type *(Parameter)
                val generalLength = reader.readValueLength()
                if (generalLength <= 0) {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.INVALID_CONTENT_TYPE,
                        "Empty WSP Content-general-form",
                    )
                }
                val slice =
                    reader.readBoundedSlice(
                        byteCount = generalLength,
                        capBytes = reader.limits.maxPartHeaderBytes,
                        capReason = MmsDecodeFailureReason.HEADER_EXCEEDS_MAX_BYTES,
                    )
                val mediaType = readMediaType(slice)
                parseParameters(slice, mediaType)
            }
            (lead and 0x80) != 0 -> {
                // Constrained-media Short-integer
                val code = reader.readShortInteger()
                val mime = wellKnownCodeToMime[code] ?: "application/x-wap-unknown-$code"
                WspContentType(mimeType = mime)
            }
            else -> {
                // Constrained-media Extension-media (NUL-terminated ASCII MIME string)
                val mime = reader.readNullTerminatedAscii().trim()
                if (mime.isEmpty()) {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.INVALID_CONTENT_TYPE,
                        "Blank WSP Content-Type string",
                    )
                }
                WspContentType(mimeType = mime)
            }
        }
    }

    private fun readMediaType(slice: BoundedWspReader): String {
        val lead = slice.peekUnsignedByte()
        return when {
            (lead and 0x80) != 0 -> {
                val code = slice.readShortInteger()
                wellKnownCodeToMime[code] ?: "application/x-wap-unknown-$code"
            }
            lead in 1..30 -> {
                val code = slice.readLongInteger().toInt()
                wellKnownCodeToMime[code] ?: "application/x-wap-unknown-$code"
            }
            else -> {
                val mime = slice.readNullTerminatedAscii().trim()
                if (mime.isEmpty()) {
                    throw MmsCodecException(
                        MmsDecodeFailureReason.INVALID_CONTENT_TYPE,
                        "Blank media type inside Content-general-form",
                    )
                }
                mime
            }
        }
    }

    private fun parseParameters(
        slice: BoundedWspReader,
        mimeType: String,
    ): WspContentType {
        var charsetMib: Int? = null
        var typeParam: String? = null
        var startParam: String? = null
        var startInfoParam: String? = null
        var nameParam: String? = null
        var filenameParam: String? = null
        val extras = LinkedHashMap<String, String>()

        while (slice.hasRemaining) {
            val lead = slice.peekUnsignedByte()
            if ((lead and 0x80) != 0 || lead in 1..30) {
                val paramToken = slice.readIntegerValue().toInt()
                when (paramToken) {
                    PARAM_CHARSET -> {
                        charsetMib = readCharsetParameterValue(slice)
                    }
                    PARAM_TYPE_REL, PARAM_TYPE_INTEGER -> {
                        typeParam = readConstrainedOrTextParameterValue(slice)
                    }
                    PARAM_START_DEPRECATED, PARAM_START -> {
                        startParam = readTextOrQuotedParameterValue(slice)
                    }
                    PARAM_START_INFO_DEPRECATED, PARAM_START_INFO -> {
                        startInfoParam = readTextOrQuotedParameterValue(slice)
                    }
                    PARAM_NAME_DEPRECATED, PARAM_NAME -> {
                        nameParam = readTextOrQuotedParameterValue(slice)
                    }
                    PARAM_FILENAME_DEPRECATED, PARAM_FILENAME -> {
                        filenameParam = readTextOrQuotedParameterValue(slice)
                    }
                    PARAM_Q, PARAM_LEVEL, PARAM_MAX_AGE, PARAM_SEC -> {
                        slice.skipSelfFramingWspValue()
                    }
                    PARAM_DOMAIN, PARAM_PATH -> {
                        extras["wsp-param-0x${paramToken.toString(16)}"] = readTextOrQuotedParameterValue(slice)
                    }
                    else -> {
                        // Tolerate non-standard carrier binary WSP parameter tokens inside bounded slice
                        val captured = readGenericParameterAsText(slice)
                        extras["x-wsp-0x${paramToken.toString(16)}"] = captured
                    }
                }
            } else {
                // Untyped-parameter: Token-text + Untyped-value
                val paramName = slice.readNullTerminatedAscii().trim()
                val paramVal = if (slice.hasRemaining) readGenericParameterAsText(slice) else ""
                if (paramName.isNotEmpty()) {
                    when (paramName.lowercase(Locale.ROOT)) {
                        "type" -> typeParam = paramVal
                        "start" -> startParam = paramVal
                        "start-info" -> startInfoParam = paramVal
                        "name" -> nameParam = paramVal
                        "filename" -> filenameParam = paramVal
                        else -> extras[paramName] = paramVal
                    }
                }
            }
        }

        return WspContentType(
            mimeType = mimeType,
            charsetMibEnum = charsetMib,
            typeParam = typeParam,
            startParam = startParam,
            startInfoParam = startInfoParam,
            nameParam = nameParam,
            filenameParam = filenameParam,
            extraParameters = extras,
        )
    }

    private fun readCharsetParameterValue(slice: BoundedWspReader): Int {
        val next = slice.peekUnsignedByte()
        return when {
            next == 0x80 -> {
                // Any-charset = <Octet 128> -> MIBenum 0
                slice.readUnsignedByte()
                MmsCharset.ANY.mibEnum
            }
            (next and 0x80) != 0 || next in 1..30 -> slice.readIntegerValue().toInt()
            else -> {
                val name = slice.readNullTerminatedAscii(stripDoubleQuote = true).trim().lowercase(Locale.ROOT)
                MmsCharset.entries.firstOrNull { it.mimeName == name }?.mibEnum ?: MmsCharset.MIB_UTF_8
            }
        }
    }

    private fun readConstrainedOrTextParameterValue(slice: BoundedWspReader): String {
        val next = slice.peekUnsignedByte()
        return if ((next and 0x80) != 0 || next in 1..30) {
            val code = slice.readIntegerValue().toInt()
            wellKnownCodeToMime[code] ?: code.toString()
        } else {
            readTextOrQuotedParameterValue(slice)
        }
    }

    private fun readTextOrQuotedParameterValue(slice: BoundedWspReader): String = slice.readNullTerminatedAscii(stripDoubleQuote = true)

    private fun readGenericParameterAsText(slice: BoundedWspReader): String {
        val next = slice.peekUnsignedByte()
        return when {
            (next and 0x80) != 0 -> slice.readShortInteger().toString()
            next in 1..30 -> slice.readLongInteger().toString()
            next == 0 -> {
                slice.readUnsignedByte()
                ""
            }
            next == BoundedWspReader.WSP_LENGTH_QUOTE -> {
                slice.skipSelfFramingWspValue()
                ""
            }
            else -> slice.readNullTerminatedAscii(stripDoubleQuote = true)
        }
    }
}
