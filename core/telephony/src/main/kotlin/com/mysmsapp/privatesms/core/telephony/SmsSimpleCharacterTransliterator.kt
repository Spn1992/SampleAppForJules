package com.mysmsapp.privatesms.core.telephony

import java.text.Normalizer

/**
 * Pure transliterator converting common non-GSM-7 typographic punctuation, non-breaking spaces,
 * and Latin diacritics into GSM-7 equivalents so SMS messages avoid accidental 70-character
 * UCS-2 segmentation.
 *
 * Non-Latin scripts (e.g., Devanagari) and emoji are left untouched.
 */
object SmsSimpleCharacterTransliterator {
    private const val GSM7_SPECIAL_CHARS = "£¥èéùìòÇØøÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ¤¡ÄÖÑÜ§¿äöñüà€^{}\\[~]|"

    private val directReplacements: Map<Char, String> =
        mapOf(
            '\u2018' to "'", // left single quotation mark
            '\u2019' to "'", // right single quotation mark
            '\u201A' to "'", // single low-9 quotation mark
            '\u201B' to "'", // single high-reversed-9 quotation mark
            '\u2032' to "'", // prime
            '\u0060' to "'", // grave accent (not in GSM-7)
            '\u00B4' to "'", // acute accent
            '\u201C' to "\"", // left double quotation mark
            '\u201D' to "\"", // right double quotation mark
            '\u201E' to "\"", // double low-9 quotation mark
            '\u201F' to "\"", // double high-reversed-9 quotation mark
            '\u2033' to "\"", // double prime
            '\u00AB' to "\"", // left guillemet
            '\u00BB' to "\"", // right guillemet
            '\u2010' to "-", // hyphen
            '\u2011' to "-", // non-breaking hyphen
            '\u2012' to "-", // figure dash
            '\u2013' to "-", // en dash
            '\u2014' to "-", // em dash
            '\u2015' to "-", // horizontal bar
            '\u2212' to "-", // minus sign
            '\u2026' to "...", // horizontal ellipsis
            '\u00A0' to " ", // non-breaking space
            '\u2007' to " ", // figure space
            '\u202F' to " ", // narrow no-break space
            '\u2022' to "*", // bullet
            '\u00B7' to ".", // middle dot
            '\u0152' to "OE", // Latin capital ligature OE
            '\u0153' to "oe", // Latin small ligature oe
            '\u0141' to "L", // Latin capital L with stroke
            '\u0142' to "l", // Latin small l with stroke
            '\u0110' to "D", // Latin capital D with stroke
            '\u0111' to "d", // Latin small d with stroke
            '\u00D7' to "x", // multiplication sign
            '\u00F7' to "/", // division sign
            '\u00A9' to "(c)", // copyright sign
            '\u00AE' to "(R)", // registered sign
            '\u2122' to "TM", // trade mark sign
        )

    private val combiningMarksRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun transliterate(text: String): String {
        if (text.isEmpty()) return text
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val builder = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (isGsm7Char(ch)) {
                builder.append(ch)
                continue
            }
            val direct = directReplacements[ch]
            if (direct != null) {
                builder.append(direct)
                continue
            }
            val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
            val stripped = combiningMarksRegex.replace(decomposed, "")
            if (stripped.isNotEmpty() && stripped.all(::isGsm7Char)) {
                builder.append(stripped)
            } else {
                builder.append(ch)
            }
        }
        return builder.toString()
    }

    fun hasConvertibleCharacters(text: String): Boolean {
        if (text.isEmpty()) return false
        return transliterate(text) != text
    }

    private fun isGsm7Char(ch: Char): Boolean {
        val code = ch.code
        if (code in 0x20..0x7E && ch != '`') return true
        if (ch == '\n' || ch == '\r') return true
        return ch in GSM7_SPECIAL_CHARS
    }
}
