package com.mysmsapp.privatesms.feature.backup

import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Canonicalizes SMS/MMS participant addresses into deterministic strings for restore fingerprinting:
 * - Phone numbers are normalized to ITU-T E.164 (`+<countryCode><subscriberDigits>`), stripping
 *   formatting punctuation and Unicode bidi/directionality marks.
 * - Short codes (`<= 6` digits without `+`, e.g., `1909`, `121`) are preserved verbatim.
 * - Alphanumeric & TRAI sender headers (e.g., `vm-hdfcbk-t` -> `VM-HDFCBK-T`) are normalized to
 *   NFC, whitespace-collapsed, and uppercased in `Locale.ROOT`.
 * - Email addresses (`user@domain`) are normalized to NFC and lowercased in `Locale.ROOT`.
 */
@Singleton
class SenderAddressNormalizer(
    private val defaultCountryCallingCode: String = DEFAULT_COUNTRY_CALLING_CODE,
) {
    @Inject
    constructor() : this(DEFAULT_COUNTRY_CALLING_CODE)
    init {
        require(defaultCountryCallingCode.isNotEmpty() && defaultCountryCallingCode.all { it.isDigit() }) {
            "defaultCountryCallingCode must consist of ASCII digits"
        }
    }

    fun normalize(rawAddress: String?): String {
        if (rawAddress.isNullOrBlank()) {
            return ""
        }

        val nfc = Normalizer.normalize(rawAddress, Normalizer.Form.NFC)
        val stripped = stripFormattingAndBidiControls(nfc).trim()
        if (stripped.isEmpty()) {
            return ""
        }

        // Email address (MMS email gateway or RCS/email bridge)
        if ('@' in stripped) {
            return stripped.lowercase(Locale.ROOT)
        }

        // Alphanumeric / TRAI sender header (e.g., VM-HDFCBK-T, JD-ZOMATO-S, insert-address-token)
        if (stripped.any { it.isLetter() }) {
            return stripped
                .replace(WHITESPACE_REGEX, " ")
                .uppercase(Locale.ROOT)
        }

        return normalizePhoneNumber(stripped)
    }

    private fun normalizePhoneNumber(input: String): String {
        val cleaned = buildString(input.length) {
            input.forEachIndexed { index, ch ->
                when {
                    ch == '+' && isEmpty() && index == 0 -> append('+')
                    ch in '0'..'9' -> append(ch)
                    ch.isDigit() -> append(Character.digit(ch, 10))
                    isVisualPhoneSeparator(ch) -> Unit
                    else -> append(ch)
                }
            }
        }

        if (cleaned.isEmpty() || cleaned == "+") {
            return ""
        }

        // Already explicit international E.164 (+<digits>)
        if (cleaned.startsWith('+')) {
            val digits = cleaned.substring(1)
            return if (digits.all { it in '0'..'9' } && digits.length in 1..MAX_E164_DIGITS) {
                "+$digits"
            } else {
                cleaned
            }
        }

        // Non-digit symbol remained (e.g. "*123#"): return cleaned representation as-is
        if (!cleaned.all { it in '0'..'9' }) {
            return cleaned
        }

        // International 00-prefixed number (e.g. 00919876543210 -> +919876543210)
        if (cleaned.startsWith("00") && cleaned.length > 6) {
            val intlDigits = cleaned.substring(2)
            if (intlDigits.length in 1..MAX_E164_DIGITS) {
                return "+$intlDigits"
            }
        }

        // Short codes (e.g. 1909 DND reporting in India, carrier short codes) must stay untouched
        if (cleaned.length <= SHORT_CODE_MAX_DIGITS) {
            return cleaned
        }

        // 10-digit national subscriber number (India & NANP standard 10-digit mobile length)
        if (cleaned.length == NATIONAL_SUBSCRIBER_LENGTH) {
            return "+$defaultCountryCallingCode$cleaned"
        }

        // Trunk '0'-prefixed national subscriber number (e.g. 09876543210 -> +919876543210)
        if (cleaned.length == NATIONAL_SUBSCRIBER_LENGTH + 1 && cleaned.startsWith('0')) {
            return "+$defaultCountryCallingCode${cleaned.substring(1)}"
        }

        // Country-code-prefixed number missing '+' (e.g. 919876543210 -> +919876543210)
        if (
            cleaned.startsWith(defaultCountryCallingCode) &&
            cleaned.length == defaultCountryCallingCode.length + NATIONAL_SUBSCRIBER_LENGTH
        ) {
            return "+$cleaned"
        }

        // Fallback for 7..15-digit international numbers stored without leading '+'
        if (cleaned.length in 7..MAX_E164_DIGITS) {
            return "+$cleaned"
        }

        return cleaned
    }

    private fun stripFormattingAndBidiControls(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (!isBidiOrZeroWidthControl(ch)) {
                append(ch)
            }
        }
    }

    private fun isBidiOrZeroWidthControl(ch: Char): Boolean =
        ch in '\u200B'..'\u200F' ||
            ch in '\u202A'..'\u202E' ||
            ch in '\u2066'..'\u2069' ||
            ch == '\uFEFF'

    private fun isVisualPhoneSeparator(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\u00A0' ||
            ch == '-' || ch == '(' || ch == ')' || ch == '.' || ch == '/'

    companion object {
        /** Default country calling code per `SPEC.md` Section 0 (India first: `+91`). */
        const val DEFAULT_COUNTRY_CALLING_CODE: String = "91"
        private const val SHORT_CODE_MAX_DIGITS: Int = 6
        private const val NATIONAL_SUBSCRIBER_LENGTH: Int = 10
        private const val MAX_E164_DIGITS: Int = 15
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
