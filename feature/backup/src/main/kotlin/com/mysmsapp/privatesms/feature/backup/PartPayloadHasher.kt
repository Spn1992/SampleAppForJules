package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.UnicodeNfcFastPath
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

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
 * - Binary attachments (`image/jpeg`, `video/mp4`, `audio/amr`, etc.) are streamed in fixed
 *   [BUFFER_SIZE_BYTES] (`8 KiB`) chunks so large media payloads never allocate full-attachment
 *   heap buffers under the `256 MiB` heap cap.
 * - Inline textual parts (`Telephony.Mms.Part.TEXT`) are normalized to Unicode NFC and encoded as
 *   UTF-8 via [hashTextNfc] / [sha256TextNfcHex] to produce canonical [PartPayloadDigest] values.
 */
object PartPayloadHasher {
    const val BUFFER_SIZE_BYTES: Int = 8 * 1024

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
        val normalized = UnicodeNfcFastPath.normalizeNfc(text)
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
