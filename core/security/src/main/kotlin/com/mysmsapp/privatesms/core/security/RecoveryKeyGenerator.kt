package com.mysmsapp.privatesms.core.security

import java.security.SecureRandom

object RecoveryKeyGenerator {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val KEY_GROUPS = 8
    private const val CHARS_PER_GROUP = 4
    private const val EXPECTED_NORMALIZED_LENGTH = KEY_GROUPS * CHARS_PER_GROUP
    private val secureRandom = SecureRandom()

    fun generatePrintableRecoveryKey(): String {
        val raw = StringBuilder(EXPECTED_NORMALIZED_LENGTH + KEY_GROUPS - 1)
        for (group in 0 until KEY_GROUPS) {
            if (group > 0) raw.append('-')
            repeat(CHARS_PER_GROUP) {
                val index = secureRandom.nextInt(ALPHABET.length)
                raw.append(ALPHABET[index])
            }
        }
        return raw.toString()
    }

    fun normalize(recoveryKey: String): CharArray {
        val cleaned =
            buildString {
                for (ch in recoveryKey) {
                    if (ch != '-' && !ch.isWhitespace()) {
                        append(ch.uppercaseChar())
                    }
                }
            }
        require(cleaned.length == EXPECTED_NORMALIZED_LENGTH && cleaned.all { it in ALPHABET }) {
            "Invalid printable recovery key format"
        }
        return cleaned.toCharArray()
    }
}
