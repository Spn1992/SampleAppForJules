package com.mysmsapp.privatesms.core.model

import java.text.Normalizer

/**
 * Zero-allocation 7-bit ASCII fast-path for Unicode NFC normalization.
 *
 * Every Unicode code point in `U+0000..U+007F` is already in canonical NFC form and cannot
 * compose with any adjacent ASCII code point. Scanning for `ch.code < 0x80` lets pure ASCII
 * strings bypass [Normalizer.normalize] completely and return by reference identity without
 * allocating intermediate buffers.
 */
object UnicodeNfcFastPath {
    private const val ASCII_LIMIT: Int = 0x80

    /**
     * Returns `true` if every UTF-16 code unit in [text] is 7-bit ASCII (`ch.code < 0x80`).
     */
    fun isAscii(text: String): Boolean {
        for (i in 0 until text.length) {
            if (text[i].code >= ASCII_LIMIT) {
                return false
            }
        }
        return true
    }

    /**
     * Returns [text] unchanged (by reference identity) when it consists solely of 7-bit ASCII
     * characters, or delegates to `Normalizer.normalize(text, Normalizer.Form.NFC)` otherwise.
     */
    fun normalizeNfc(text: String): String =
        if (isAscii(text)) {
            text
        } else {
            Normalizer.normalize(text, Normalizer.Form.NFC)
        }
}
