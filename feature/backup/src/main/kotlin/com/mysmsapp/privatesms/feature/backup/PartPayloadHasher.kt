package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.net.Uri
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer

/**
 * Streaming SHA-256 payload hasher for `Telephony.Mms.Part` rows.
 *
 * Binary attachments (`image/jpeg`, `video/mp4`, `audio/amr`, `text/x-vcard`, etc.) are streamed
 * through [ContentResolver.openInputStream] in fixed [BUFFER_SIZE_BYTES] chunks so large media
 * payloads never allocate full-attachment heap buffers during backup or restore verification.
 */
object PartPayloadHasher {

    const val BUFFER_SIZE_BYTES: Int = 8 * 1024

    /**
     * Streams [inputStream] into `SHA-256` and returns a 64-character lowercase hex digest.
     */
    fun sha256Hex(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toLowercaseHex()
    }

    /**
     * Hashes an in-memory [bytes] array with `SHA-256` and returns a 64-character lowercase hex digest.
     */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).toLowercaseHex()
    }

    /**
     * Normalizes [text] to Unicode NFC, encodes as UTF-8, and returns its lowercase hex `SHA-256` digest.
     */
    fun sha256TextNfcHex(text: String): String {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        return sha256Hex(normalized.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Computes the canonical `SHA-256` payload digest for a `Telephony.Mms.Part` row at [partUri]:
     * 1. Attempts to stream binary content via [ContentResolver.openInputStream].
     * 2. When AOSP `MmsProvider` stores a text/SMIL part inline (`_data == NULL`, causing
     *    `openInputStream` to throw [FileNotFoundException] or return `null`), falls back to
     *    hashing [inlineText] normalized in Unicode NFC.
     */
    fun hashMmsPartPayload(
        contentResolver: ContentResolver,
        partUri: Uri,
        inlineText: String? = null,
    ): String {
        val stream = try {
            contentResolver.openInputStream(partUri)
        } catch (_: FileNotFoundException) {
            null
        }
        return if (stream != null) {
            stream.use { sha256Hex(it) }
        } else {
            sha256TextNfcHex(inlineText.orEmpty())
        }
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

private val HEX_DIGITS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
)
