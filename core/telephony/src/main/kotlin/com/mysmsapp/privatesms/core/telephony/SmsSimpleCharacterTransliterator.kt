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
    private const val GSM7_GREEK_BASE = 0x0393
    private const val GSM7_GREEK_MAX = 0x03A9
    private const val EURO_SIGN_CODE = 0x20AC
    private const val NO_REPLACEMENT: Char = '\u0000'

    private const val DIRECT_LATIN_MIN = 0x0060
    private const val DIRECT_LATIN_MAX = 0x0153
    private const val DIRECT_PUNCT_MIN = 0x2007
    private const val DIRECT_PUNCT_MAX = 0x2033

    private const val LATIN_NFD_MIN = 0x00C0
    private const val LATIN_NFD_MAX = 0x024F
    private const val EXTENDED_NFD_MIN = 0x1E00
    private const val EXTENDED_NFD_MAX = 0x1FFF
    private const val COMBINING_DIACRITICAL_MIN = 0x0300
    private const val COMBINING_DIACRITICAL_MAX = 0x036F

    private val gsm7LatinTable: BooleanArray =
        BooleanArray(256).apply {
            for (code in 0x20..0x7E) {
                if (code != '`'.code) {
                    this[code] = true
                }
            }
            this['\n'.code] = true
            this['\r'.code] = true
            for (ch in GSM7_SPECIAL_CHARS) {
                val code = ch.code
                if (code < size) {
                    this[code] = true
                }
            }
        }

    private val gsm7GreekMask: Int =
        run {
            var mask = 0
            for (ch in GSM7_SPECIAL_CHARS) {
                val code = ch.code
                if (code in GSM7_GREEK_BASE..GSM7_GREEK_MAX) {
                    mask = mask or (1 shl (code - GSM7_GREEK_BASE))
                }
            }
            mask
        }

    private val directLatinTable: Array<String?> =
        arrayOfNulls<String>(DIRECT_LATIN_MAX - DIRECT_LATIN_MIN + 1).apply {
            this['\u0060'.code - DIRECT_LATIN_MIN] = "'" // grave accent (not in GSM-7)
            this['\u00A0'.code - DIRECT_LATIN_MIN] = " " // non-breaking space
            this['\u00A9'.code - DIRECT_LATIN_MIN] = "(c)" // copyright sign
            this['\u00AB'.code - DIRECT_LATIN_MIN] = "\"" // left guillemet
            this['\u00AE'.code - DIRECT_LATIN_MIN] = "(R)" // registered sign
            this['\u00B4'.code - DIRECT_LATIN_MIN] = "'" // acute accent
            this['\u00B7'.code - DIRECT_LATIN_MIN] = "." // middle dot
            this['\u00BB'.code - DIRECT_LATIN_MIN] = "\"" // right guillemet
            this['\u00D7'.code - DIRECT_LATIN_MIN] = "x" // multiplication sign
            this['\u00F7'.code - DIRECT_LATIN_MIN] = "/" // division sign
            this['\u0110'.code - DIRECT_LATIN_MIN] = "D" // Latin capital D with stroke
            this['\u0111'.code - DIRECT_LATIN_MIN] = "d" // Latin small d with stroke
            this['\u0141'.code - DIRECT_LATIN_MIN] = "L" // Latin capital L with stroke
            this['\u0142'.code - DIRECT_LATIN_MIN] = "l" // Latin small l with stroke
            this['\u0152'.code - DIRECT_LATIN_MIN] = "OE" // Latin capital ligature OE
            this['\u0153'.code - DIRECT_LATIN_MIN] = "oe" // Latin small ligature oe
        }

    private val directPunctTable: Array<String?> =
        arrayOfNulls<String>(DIRECT_PUNCT_MAX - DIRECT_PUNCT_MIN + 1).apply {
            this['\u2007'.code - DIRECT_PUNCT_MIN] = " " // figure space
            this['\u2010'.code - DIRECT_PUNCT_MIN] = "-" // hyphen
            this['\u2011'.code - DIRECT_PUNCT_MIN] = "-" // non-breaking hyphen
            this['\u2012'.code - DIRECT_PUNCT_MIN] = "-" // figure dash
            this['\u2013'.code - DIRECT_PUNCT_MIN] = "-" // en dash
            this['\u2014'.code - DIRECT_PUNCT_MIN] = "-" // em dash
            this['\u2015'.code - DIRECT_PUNCT_MIN] = "-" // horizontal bar
            this['\u2018'.code - DIRECT_PUNCT_MIN] = "'" // left single quotation mark
            this['\u2019'.code - DIRECT_PUNCT_MIN] = "'" // right single quotation mark
            this['\u201A'.code - DIRECT_PUNCT_MIN] = "'" // single low-9 quotation mark
            this['\u201B'.code - DIRECT_PUNCT_MIN] = "'" // single high-reversed-9 quotation mark
            this['\u201C'.code - DIRECT_PUNCT_MIN] = "\"" // left double quotation mark
            this['\u201D'.code - DIRECT_PUNCT_MIN] = "\"" // right double quotation mark
            this['\u201E'.code - DIRECT_PUNCT_MIN] = "\"" // double low-9 quotation mark
            this['\u201F'.code - DIRECT_PUNCT_MIN] = "\"" // double high-reversed-9 quotation mark
            this['\u2022'.code - DIRECT_PUNCT_MIN] = "*" // bullet
            this['\u2026'.code - DIRECT_PUNCT_MIN] = "..." // horizontal ellipsis
            this['\u202F'.code - DIRECT_PUNCT_MIN] = " " // narrow no-break space
            this['\u2032'.code - DIRECT_PUNCT_MIN] = "'" // prime
            this['\u2033'.code - DIRECT_PUNCT_MIN] = "\"" // double prime
        }

    private val latinNfdTable: CharArray = buildNfdTable(LATIN_NFD_MIN, LATIN_NFD_MAX)
    private val extendedNfdTable: CharArray = buildNfdTable(EXTENDED_NFD_MIN, EXTENDED_NFD_MAX)

    fun transliterate(text: String): String {
        if (text.isEmpty()) return text
        val firstNonGsm7 = findFirstNonGsm7Index(text)
        if (firstNonGsm7 == -1) return text

        val normalized =
            if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) {
                text
            } else {
                Normalizer.normalize(text, Normalizer.Form.NFC)
            }
        val startIndex = if (normalized === text) firstNonGsm7 else 0
        return transliterateNormalized(normalized, startIndex)
    }

    private fun findFirstNonGsm7Index(text: String): Int {
        for (i in 0 until text.length) {
            if (!isGsm7Char(text[i])) return i
        }
        return -1
    }

    private fun transliterateNormalized(
        normalized: String,
        startIndex: Int,
    ): String {
        val normLength = normalized.length
        var builder: StringBuilder? = null
        for (i in startIndex until normLength) {
            val ch = normalized[i]
            if (isGsm7Char(ch)) {
                builder?.append(ch)
                continue
            }
            val direct = directReplacement(ch)
            if (direct != null) {
                if (builder == null) {
                    builder = StringBuilder(normLength + 8).append(normalized, 0, i)
                }
                builder.append(direct)
                continue
            }
            val nfdChar = nfdReplacement(ch)
            if (nfdChar != NO_REPLACEMENT) {
                if (builder == null) {
                    builder = StringBuilder(normLength).append(normalized, 0, i)
                }
                builder.append(nfdChar)
                continue
            }
            builder?.append(ch)
        }
        return builder?.toString() ?: normalized
    }

    fun hasConvertibleCharacters(text: String): Boolean {
        if (text.isEmpty()) return false
        var allGsm7 = true
        for (i in 0 until text.length) {
            val ch = text[i]
            if (isGsm7Char(ch)) continue
            allGsm7 = false
            if (directReplacement(ch) != null || nfdReplacement(ch) != NO_REPLACEMENT) {
                return true
            }
        }
        if (allGsm7) return false
        return !Normalizer.isNormalized(text, Normalizer.Form.NFC)
    }

    private fun directReplacement(ch: Char): String? {
        val code = ch.code
        return when {
            code in DIRECT_LATIN_MIN..DIRECT_LATIN_MAX -> directLatinTable[code - DIRECT_LATIN_MIN]
            code in DIRECT_PUNCT_MIN..DIRECT_PUNCT_MAX -> directPunctTable[code - DIRECT_PUNCT_MIN]
            code == 0x2122 -> "TM" // trade mark sign
            code == 0x2212 -> "-" // minus sign
            else -> null
        }
    }

    private fun nfdReplacement(ch: Char): Char {
        val code = ch.code
        return when {
            code in LATIN_NFD_MIN..LATIN_NFD_MAX -> latinNfdTable[code - LATIN_NFD_MIN]
            code in EXTENDED_NFD_MIN..EXTENDED_NFD_MAX -> extendedNfdTable[code - EXTENDED_NFD_MIN]
            code == 0x037E -> ';' // Greek question mark
            code == 0x038F -> 'Ω' // Greek capital letter omega with tonos
            code == 0x2126 -> 'Ω' // ohm sign
            code == 0x212A -> 'K' // kelvin sign
            code == 0x212B -> 'A' // angstrom sign
            code == 0x2260 -> '=' // not equal to
            code == 0x226E -> '<' // not less-than
            code == 0x226F -> '>' // not greater-than
            else -> NO_REPLACEMENT
        }
    }

    private fun buildNfdTable(
        minCode: Int,
        maxCode: Int,
    ): CharArray {
        val table = CharArray(maxCode - minCode + 1)
        for (code in minCode..maxCode) {
            val ch = code.toChar()
            if (isGsm7Char(ch) || directReplacement(ch) != null) continue
            val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
            var singleChar = NO_REPLACEMENT
            var keptCount = 0
            var allGsm7 = true
            for (i in 0 until decomposed.length) {
                val c = decomposed[i]
                if (c.code in COMBINING_DIACRITICAL_MIN..COMBINING_DIACRITICAL_MAX) continue
                if (!isGsm7Char(c)) {
                    allGsm7 = false
                    break
                }
                singleChar = c
                keptCount++
            }
            if (allGsm7 && keptCount == 1) {
                table[code - minCode] = singleChar
            }
        }
        return table
    }

    private fun isGsm7Char(ch: Char): Boolean {
        val code = ch.code
        if (code < gsm7LatinTable.size) return gsm7LatinTable[code]
        if (code == EURO_SIGN_CODE) return true
        if (code in GSM7_GREEK_BASE..GSM7_GREEK_MAX) {
            return (gsm7GreekMask and (1 shl (code - GSM7_GREEK_BASE))) != 0
        }
        return false
    }
}
