package com.mysmsapp.privatesms.core.security

object RecoveryKeyGenerator {
    private const val LEGACY_V1_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val LEGACY_V1_NORMALIZED_LENGTH = 32

    /**
     * Generates a 256-bit (32-byte) printable recovery key encoded in unambiguous Crockford Base32
     * (`13` groups of `4` characters separated by `-`).
     */
    fun generatePrintableRecoveryKey(): String = RecoveryKey.generate().printableCode

    /**
     * Normalizes a legacy v1 (32-character) printable recovery key for backward-compatible
     * decryption of `formatVersion = 1` archives.
     */
    fun normalize(recoveryKey: String): CharArray {
        val cleaned = buildString {
            for (ch in recoveryKey) {
                if (ch != '-' && !ch.isWhitespace()) {
                    append(ch.uppercaseChar())
                }
            }
        }
        require(cleaned.length == LEGACY_V1_NORMALIZED_LENGTH && cleaned.all { it in LEGACY_V1_ALPHABET }) {
            "Invalid legacy v1 printable recovery key format"
        }
        return cleaned.toCharArray()
    }
}
