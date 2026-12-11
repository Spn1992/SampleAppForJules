package com.mysmsapp.privatesms.core.security

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Utilities for handling and deterministically zeroizing sensitive in-memory key material
 * and passphrases without allocating immutable JVM [String] instances.
 */
object SecretMemory {
    fun zeroize(bytes: ByteArray?) {
        bytes?.fill(0)
    }

    fun zeroize(chars: CharArray?) {
        chars?.fill('\u0000')
    }

    fun zeroize(buffer: ByteBuffer?) {
        if (buffer == null || buffer.isReadOnly) return
        val duplicate = buffer.duplicate()
        duplicate.clear()
        while (duplicate.hasRemaining()) {
            duplicate.put(0.toByte())
        }
    }

    /**
     * Encodes [chars] into UTF-8 bytes without creating an intermediate [String],
     * zeroizing the temporary [ByteBuffer] before returning an exact-length array.
     */
    fun charArrayToUtf8Bytes(chars: CharArray): ByteArray {
        val encoder =
            StandardCharsets.UTF_8
                .newEncoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val maxBytes =
            (chars.size.toLong() * encoder.maxBytesPerChar().toLong())
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        val byteBuffer = ByteBuffer.allocate(maxBytes)
        try {
            val charBuffer = CharBuffer.wrap(chars)
            val encodeResult = encoder.encode(charBuffer, byteBuffer, true)
            if (encodeResult.isError) {
                encodeResult.throwException()
            }
            val flushResult = encoder.flush(byteBuffer)
            if (flushResult.isError) {
                flushResult.throwException()
            }
            byteBuffer.flip()
            val exact = ByteArray(byteBuffer.remaining())
            byteBuffer.get(exact)
            return exact
        } finally {
            zeroize(byteBuffer)
        }
    }

    fun constantTimeEquals(
        first: ByteArray,
        second: ByteArray,
    ): Boolean = MessageDigest.isEqual(first, second)
}
