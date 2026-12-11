package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Canonical SHA-256 digest and byte count for a `Telephony.Mms.Part` payload.
 */
data class PartPayloadDigest(
    val sha256Hex: String,
    val byteSize: Long,
)

/**
 * Streaming SHA-256 payload hasher for `Telephony.Mms.Part` rows.
 *
 * - Binary attachments (`image/jpeg`, `video/mp4`, `audio/amr`, etc.) are streamed through
 *   [ContentResolver.openInputStream] in fixed [BUFFER_SIZE_BYTES] (`8 KiB`) chunks so large media
 *   payloads never allocate full-attachment heap buffers under the `256 MiB` heap cap.
 * - Textual parts (`text/<subtype>`, `application/smil`, `application/smil+xml`) up to
 *   [MAX_NORMALIZED_TEXT_BYTES] are decoded as UTF-8 and normalized to Unicode NFC so file-backed
 *   `_data` parts produce the exact same [PartPayloadDigest] (`sha256Hex` and canonical UTF-8
 *   `byteSize`) as inline `Telephony.Mms.Part.TEXT` rows; oversized textual streams fall back
 *   seamlessly to `8 KiB` chunked hashing.
 */
object PartPayloadHasher {
    const val BUFFER_SIZE_BYTES: Int = 8 * 1024
    const val MAX_NORMALIZED_TEXT_BYTES: Int = 1 * 1024 * 1024

    /**
     * Streams [inputStream] into `SHA-256` in [BUFFER_SIZE_BYTES] chunks and returns both its
     * 64-character lowercase hex digest and total byte count.
     */
    fun hashStream(inputStream: InputStream): PartPayloadDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var totalBytes = 0L
        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
                totalBytes += read
            }
        }
        return PartPayloadDigest(
            sha256Hex = digest.digest().toLowercaseHex(),
            byteSize = totalBytes,
        )
    }

    /**
     * Streams [inputStream] into `SHA-256` and returns a 64-character lowercase hex digest.
     */
    fun sha256Hex(inputStream: InputStream): String = hashStream(inputStream).sha256Hex

    /**
     * Hashes an in-memory [bytes] array with `SHA-256` and returns its [PartPayloadDigest].
     */
    fun hashBytes(bytes: ByteArray): PartPayloadDigest =
        PartPayloadDigest(
            sha256Hex = sha256Hex(bytes),
            byteSize = bytes.size.toLong(),
        )

    /**
     * Hashes an in-memory [bytes] array with `SHA-256` and returns a 64-character lowercase hex digest.
     */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).toLowercaseHex()
    }

    /**
     * Normalizes [text] to Unicode NFC, encodes as UTF-8, and returns its canonical
     * [PartPayloadDigest] (`sha256Hex` and canonical UTF-8 `byteSize`).
     */
    fun hashTextNfc(text: String): PartPayloadDigest {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val utf8Bytes = normalized.toByteArray(StandardCharsets.UTF_8)
        return PartPayloadDigest(
            sha256Hex = sha256Hex(utf8Bytes),
            byteSize = utf8Bytes.size.toLong(),
        )
    }

    /**
     * Normalizes [text] to Unicode NFC, encodes as UTF-8, and returns its lowercase hex `SHA-256` digest.
     */
    fun sha256TextNfcHex(text: String): String = hashTextNfc(text).sha256Hex

    /**
     * Computes the canonical [PartPayloadDigest] (`sha256Hex` and canonical `byteSize`) for a
     * `Telephony.Mms.Part` row at [partUri]:
     * 1. Attempts to open the part stream via [ContentResolver.openInputStream].
     * 2. For `text/<subtype>` and `application/smil` (`+xml`) streams within [MAX_NORMALIZED_TEXT_BYTES],
     *    decodes UTF-8 and applies Unicode NFC normalization so `_data` file parts match inline
     *    `Part.TEXT` (falling back to chunked streaming if the stream exceeds the cap).
     * 3. For binary media attachments, streams in fixed [BUFFER_SIZE_BYTES] (`8 KiB`) chunks.
     * 4. When `_data == NULL` (causing `openInputStream` to throw [FileNotFoundException] or return
     *    `null`), hashes [inlineText] normalized in Unicode NFC.
     */
    fun hashMmsPartPayload(
        contentResolver: ContentResolver,
        partUri: Uri,
        inlineText: String? = null,
        contentType: String? = null,
    ): PartPayloadDigest {
        val stream =
            try {
                contentResolver.openInputStream(partUri)
            } catch (_: FileNotFoundException) {
                null
            }
        return if (stream != null) {
            stream.use { input ->
                if (isTextualMmsContentType(contentType)) {
                    hashTextStreamWithCap(
                        inputStream = input,
                        inlineText = inlineText,
                        maxNormalizedBytes = MAX_NORMALIZED_TEXT_BYTES,
                    )
                } else {
                    hashStream(input)
                }
            }
        } else {
            hashTextNfc(inlineText.orEmpty())
        }
    }

    internal fun isTextualMmsContentType(contentType: String?): Boolean {
        val baseMime =
            contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
                ?: return false
        return baseMime.startsWith("text/") ||
            baseMime == "application/smil" ||
            baseMime == "application/smil+xml"
    }

    internal fun hashTextStreamWithCap(
        inputStream: InputStream,
        inlineText: String? = null,
        maxNormalizedBytes: Int = MAX_NORMALIZED_TEXT_BYTES,
    ): PartPayloadDigest {
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var collected: ByteArrayOutputStream? = ByteArrayOutputStream()
        var overflowDigest: MessageDigest? = null
        var overflowTotalBytes = 0L

        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            if (read == 0) continue

            val activeCollector = collected
            if (activeCollector != null) {
                if (activeCollector.size().toLong() + read.toLong() <= maxNormalizedBytes.toLong()) {
                    activeCollector.write(buffer, 0, read)
                } else {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val prefix = activeCollector.toByteArray()
                    collected = null
                    if (prefix.isNotEmpty()) {
                        digest.update(prefix)
                    }
                    digest.update(buffer, 0, read)
                    overflowTotalBytes = prefix.size.toLong() + read.toLong()
                    overflowDigest = digest
                }
            } else {
                overflowDigest!!.update(buffer, 0, read)
                overflowTotalBytes += read.toLong()
            }
        }

        val finalDigest = overflowDigest
        if (finalDigest != null) {
            return PartPayloadDigest(
                sha256Hex = finalDigest.digest().toLowercaseHex(),
                byteSize = overflowTotalBytes,
            )
        }

        val rawBytes = collected!!.toByteArray()
        if (rawBytes.isEmpty() && !inlineText.isNullOrEmpty()) {
            return hashTextNfc(inlineText)
        }
        val decoded = String(rawBytes, StandardCharsets.UTF_8)
        return hashTextNfc(decoded)
    }
}

internal fun ByteArray.toLowercaseHex(): String {
    val chars = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return String(chars)
}

private val HEX_DIGITS =
    charArrayOf(
        '0',
        '1',
        '2',
        '3',
        '4',
        '5',
        '6',
        '7',
        '8',
        '9',
        'a',
        'b',
        'c',
        'd',
        'e',
        'f',
    )
