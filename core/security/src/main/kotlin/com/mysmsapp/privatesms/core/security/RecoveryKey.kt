package com.mysmsapp.privatesms.core.security

import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * Printable 256-bit (32-byte) backup recovery key encoded in unambiguous Crockford Base32
 * (`13` groups of `4` characters separated by `-`, e.g. `ABCD-EFGH-...`).
 *
 * Raw entropy is decoded on demand and zeroized immediately after key derivation.
 */
class RecoveryKey private constructor(
    val printableCode: String,
) {
    /**
     * Decodes the 32-byte raw entropy, passes it to [block], and zeroizes the buffer in `finally`.
     */
    inline fun <T> withRawBytes(block: (ByteArray) -> T): T {
        val raw = decodeRawBytes()
        return try {
            block(raw)
        } finally {
            SecretMemory.zeroize(raw)
        }
    }

    @PublishedApi
    internal fun decodeRawBytes(): ByteArray = decodePrintable(printableCode)

    override fun toString(): String = "RecoveryKey(REDACTED)"

    companion object {
        const val KEY_BYTES = 32
        const val CROCKFORD_LENGTH = 52 // ceil(256 / 5) = 52 chars (4 zero padding bits)
        private const val GROUP_SIZE = 4
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        private val DECODE_TABLE =
            IntArray(128) { -1 }.apply {
                ALPHABET.forEachIndexed { index, ch ->
                    this[ch.code] = index
                    this[ch.lowercaseChar().code] = index
                }
                // Crockford human-transcription aliases
                this['O'.code] = 0
                this['o'.code] = 0
                this['I'.code] = 1
                this['i'.code] = 1
                this['L'.code] = 1
                this['l'.code] = 1
            }

        fun generate(secureRandom: SecureRandom = SecureRandom()): RecoveryKey {
            val raw = ByteArray(KEY_BYTES)
            return try {
                secureRandom.nextBytes(raw)
                fromRawBytes(raw)
            } finally {
                SecretMemory.zeroize(raw)
            }
        }

        fun fromRawBytes(rawBytes: ByteArray): RecoveryKey {
            require(rawBytes.size == KEY_BYTES) {
                "Recovery key must be exactly $KEY_BYTES bytes (256 bits), got ${rawBytes.size}"
            }
            val encodedChars = CharArray(CROCKFORD_LENGTH)
            try {
                var bitBuffer = 0
                var bitsInBuffer = 0
                var charIndex = 0

                for (b in rawBytes) {
                    bitBuffer = (bitBuffer shl 8) or (b.toInt() and 0xFF)
                    bitsInBuffer += 8
                    while (bitsInBuffer >= 5) {
                        bitsInBuffer -= 5
                        val symbol = (bitBuffer ushr bitsInBuffer) and 0x1F
                        encodedChars[charIndex++] = ALPHABET[symbol]
                    }
                }
                if (bitsInBuffer > 0) {
                    val symbol = (bitBuffer shl (5 - bitsInBuffer)) and 0x1F
                    encodedChars[charIndex++] = ALPHABET[symbol]
                }
                check(charIndex == CROCKFORD_LENGTH)

                val formatted =
                    buildString(CROCKFORD_LENGTH + (CROCKFORD_LENGTH / GROUP_SIZE) - 1) {
                        for (i in encodedChars.indices) {
                            if (i > 0 && i % GROUP_SIZE == 0) append('-')
                            append(encodedChars[i])
                        }
                    }
                return RecoveryKey(formatted)
            } finally {
                SecretMemory.zeroize(encodedChars)
            }
        }

        fun parse(userInput: CharSequence): RecoveryKey {
            val raw = decodePrintable(userInput)
            return try {
                fromRawBytes(raw)
            } finally {
                SecretMemory.zeroize(raw)
            }
        }

        @PublishedApi
        internal fun decodePrintable(input: CharSequence): ByteArray {
            val cleaned = CharArray(CROCKFORD_LENGTH)
            var count = 0
            try {
                for (i in 0 until input.length) {
                    val ch = input[i]
                    if (ch == '-' || ch.isWhitespace()) continue
                    if (count >= CROCKFORD_LENGTH) {
                        throw GeneralSecurityException("Invalid recovery key length: exceeds $CROCKFORD_LENGTH Base32 symbols")
                    }
                    cleaned[count++] = ch
                }
                if (count != CROCKFORD_LENGTH) {
                    throw GeneralSecurityException(
                        "Invalid recovery key length: expected $CROCKFORD_LENGTH Base32 symbols, got $count",
                    )
                }

                val out = ByteArray(KEY_BYTES)
                var bitBuffer = 0
                var bitsInBuffer = 0
                var outIndex = 0
                try {
                    for (i in 0 until count) {
                        val code = cleaned[i].code
                        val value = if (code in 0 until 128) DECODE_TABLE[code] else -1
                        if (value < 0) {
                            throw GeneralSecurityException("Invalid character in recovery key at symbol ${i + 1}")
                        }
                        bitBuffer = (bitBuffer shl 5) or value
                        bitsInBuffer += 5
                        if (bitsInBuffer >= 8) {
                            bitsInBuffer -= 8
                            if (outIndex < KEY_BYTES) {
                                out[outIndex++] = ((bitBuffer ushr bitsInBuffer) and 0xFF).toByte()
                            }
                        }
                    }
                    // Remaining 4 padding bits must be zero for canonical 256-bit representation.
                    val paddingMask = (1 shl bitsInBuffer) - 1
                    if ((bitBuffer and paddingMask) != 0) {
                        throw GeneralSecurityException("Invalid recovery key checksum/padding bits")
                    }
                    return out
                } catch (t: Throwable) {
                    SecretMemory.zeroize(out)
                    throw t
                }
            } finally {
                SecretMemory.zeroize(cleaned)
            }
        }
    }
}
