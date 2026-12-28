package com.mysmsapp.privatesms.feature.backup.export

import com.mysmsapp.privatesms.core.common.XmlExportSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlSerializer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64

internal data class XmlMmsPartSpec(
    val seq: Int,
    val contentType: String,
    val name: String,
    val contentLocation: String,
    val inlineText: String?,
    val openBinaryStream: (() -> InputStream)?,
)

internal class XmlMmsMediaAccumulator {
    var exportedMediaCount: Int = 0
        private set
    var omittedMediaCount: Int = 0
        private set

    fun recordExported() {
        exportedMediaCount++
    }

    fun recordOmitted() {
        omittedMediaCount++
    }
}

/**
 * Streams MMS `<part>` elements into SyncTech SMS Backup & Restore XML, writing binary payloads
 * directly to the underlying [OutputStream] in fixed multiple-of-3-byte base64 chunks so full
 * attachments are never materialized in heap memory.
 */
internal object XmlMmsPartStreamWriter {
    internal const val CHUNK_SIZE_BYTES = 48 * 1024 // Exact multiple of 3 (16,384 * 3)
    private const val BASE64_CHUNK_BYTES = (CHUNK_SIZE_BYTES / 3) * 4
    private const val SMIL_MIME_TYPE = "application/smil"
    private const val TEXT_MIME_PREFIX = "text/"

    private val PART_PREFIX_BYTES = "      <part".toByteArray(Charsets.UTF_8)
    private val DATA_ATTR_OPEN_BYTES = " data=\"".toByteArray(Charsets.UTF_8)
    private val DATA_ATTR_CLOSE_TAG_BYTES = "\" />\n".toByteArray(Charsets.UTF_8)

    @Suppress("LongParameterList")
    suspend fun writeParts(
        serializer: XmlSerializer,
        rawOut: OutputStream,
        parts: List<XmlMmsPartSpec>,
        includeMmsMedia: Boolean,
        canOpenBinaryStream: () -> Boolean,
        accumulator: XmlMmsMediaAccumulator,
    ) {
        serializer.text("    ")
        serializer.startTag(null, "parts")
        serializer.text("\n")

        var rawBuffer: ByteArray? = null
        var base64Buffer: ByteArray? = null

        for (part in parts) {
            currentCoroutineContext().ensureActive()
            if (part.contentType.equals(SMIL_MIME_TYPE, ignoreCase = true)) {
                continue
            }
            if (part.inlineText != null) {
                writeTextPart(serializer, part, part.inlineText)
            } else if (includeMmsMedia) {
                if (rawBuffer == null) {
                    rawBuffer = ByteArray(CHUNK_SIZE_BYTES)
                    base64Buffer = ByteArray(BASE64_CHUNK_BYTES)
                }
                writeBinaryPart(
                    serializer = serializer,
                    rawOut = rawOut,
                    part = part,
                    canOpenBinaryStream = canOpenBinaryStream,
                    rawBuffer = rawBuffer,
                    base64Buffer = base64Buffer!!,
                    accumulator = accumulator,
                )
            }
        }

        serializer.text("    ")
        serializer.endTag(null, "parts")
        serializer.text("\n")
    }

    private fun writeTextPart(
        serializer: XmlSerializer,
        part: XmlMmsPartSpec,
        inlineText: String,
    ) {
        val redactedText = OtpRedactionFilter.redactOtps(inlineText)
        serializer.text("      ")
        serializer.startTag(null, "part")
        serializer.attribute(null, "seq", part.seq.toString())
        serializer.attribute(null, "ct", XmlExportSupport.sanitizeXmlText(part.contentType))
        part.name.trim().takeIf { it.isNotEmpty() }?.let { name ->
            serializer.attribute(null, "name", XmlExportSupport.sanitizeXmlText(name))
        }
        part.contentLocation.trim().takeIf { it.isNotEmpty() }?.let { cl ->
            serializer.attribute(null, "cl", XmlExportSupport.sanitizeXmlText(cl))
        }
        serializer.attribute(null, "text", XmlExportSupport.sanitizeXmlText(redactedText))
        serializer.endTag(null, "part")
        serializer.text("\n")
    }

    @Suppress("LongParameterList")
    private suspend fun writeBinaryPart(
        serializer: XmlSerializer,
        rawOut: OutputStream,
        part: XmlMmsPartSpec,
        canOpenBinaryStream: () -> Boolean,
        rawBuffer: ByteArray,
        base64Buffer: ByteArray,
        accumulator: XmlMmsMediaAccumulator,
    ) {
        if (!canOpenBinaryStream()) {
            return
        }
        val opener = part.openBinaryStream
        if (opener == null) {
            if (!part.contentType.startsWith(TEXT_MIME_PREFIX, ignoreCase = true)) {
                accumulator.recordOmitted()
            }
            return
        }

        val stream =
            try {
                openStreamOrNull(opener)
            } catch (_: IOException) {
                accumulator.recordOmitted()
                return
            } catch (_: SecurityException) {
                accumulator.recordOmitted()
                return
            }
        if (stream == null) {
            accumulator.recordOmitted()
            return
        }

        val firstRead = readInitialChunkOrOmit(stream, rawBuffer, accumulator)
        if (firstRead <= 0) {
            return
        }

        stream.use { input ->
            serializer.flush()
            writeBinaryPartOpeningAttributes(rawOut, part)
            rawOut.write(DATA_ATTR_OPEN_BYTES)
            streamEncodedChunks(
                input = input,
                rawOut = rawOut,
                rawBuffer = rawBuffer,
                base64Buffer = base64Buffer,
                firstRead = firstRead,
            )
            rawOut.write(DATA_ATTR_CLOSE_TAG_BYTES)
            accumulator.recordExported()
        }
    }

    private suspend fun readInitialChunkOrOmit(
        stream: InputStream,
        rawBuffer: ByteArray,
        accumulator: XmlMmsMediaAccumulator,
    ): Int {
        var keepOpen = false
        return try {
            currentCoroutineContext().ensureActive()
            readChunk(stream, rawBuffer).also { bytesRead ->
                if (bytesRead > 0) {
                    keepOpen = true
                }
            }
        } catch (cancelled: CancellationException) {
            keepOpen = true
            closeQuietly(stream)
            throw cancelled
        } catch (_: IOException) {
            keepOpen = true
            closeQuietly(stream)
            accumulator.recordOmitted()
            0
        } catch (_: SecurityException) {
            keepOpen = true
            closeQuietly(stream)
            accumulator.recordOmitted()
            0
        } finally {
            if (!keepOpen) {
                closeQuietly(stream)
            }
        }
    }

    private fun closeQuietly(stream: InputStream) {
        try {
            stream.close()
        } catch (_: IOException) {
            // Suppress close failure on a pre-emit input stream so omission or cancellation is not masked.
        }
    }

    private fun openStreamOrNull(opener: () -> InputStream): InputStream? {
        @Suppress("USELESS_ELVIS")
        return opener.invoke()
    }

    private suspend fun streamEncodedChunks(
        input: InputStream,
        rawOut: OutputStream,
        rawBuffer: ByteArray,
        base64Buffer: ByteArray,
        firstRead: Int,
    ) {
        val encoder = Base64.getEncoder()
        var bytesRead = firstRead
        while (bytesRead > 0) {
            currentCoroutineContext().ensureActive()
            if (bytesRead == rawBuffer.size) {
                val encodedLen = encoder.encode(rawBuffer, base64Buffer)
                rawOut.write(base64Buffer, 0, encodedLen)
            } else {
                val finalEncoded = encoder.encode(rawBuffer.copyOf(bytesRead))
                rawOut.write(finalEncoded)
                break
            }
            bytesRead = readChunk(input, rawBuffer)
        }
    }

    private suspend fun readChunk(
        input: InputStream,
        buffer: ByteArray,
    ): Int {
        var total = 0
        while (total < buffer.size) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun writeBinaryPartOpeningAttributes(
        rawOut: OutputStream,
        part: XmlMmsPartSpec,
    ) {
        rawOut.write(PART_PREFIX_BYTES)
        writeXmlAttribute(rawOut, "seq", part.seq.toString())
        writeXmlAttribute(rawOut, "ct", XmlExportSupport.sanitizeXmlText(part.contentType))
        part.name.trim().takeIf { it.isNotEmpty() }?.let { name ->
            writeXmlAttribute(rawOut, "name", XmlExportSupport.sanitizeXmlText(name))
        }
        part.contentLocation.trim().takeIf { it.isNotEmpty() }?.let { cl ->
            writeXmlAttribute(rawOut, "cl", XmlExportSupport.sanitizeXmlText(cl))
        }
    }

    private fun writeXmlAttribute(
        rawOut: OutputStream,
        name: String,
        value: String,
    ) {
        val sb = StringBuilder(name.length + value.length + 4)
        sb.append(' ').append(name).append("=\"")
        for (ch in value) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\n' -> sb.append("&#10;")
                '\r' -> sb.append("&#13;")
                '\t' -> sb.append("&#9;")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        rawOut.write(sb.toString().toByteArray(Charsets.UTF_8))
    }
}
