package com.mysmsapp.privatesms.core.model

import java.text.Normalizer
import java.util.Locale

/**
 * Canonicalizes SMS/MMS participant addresses into deterministic strings for restore fingerprinting,
 * vaulted-thread matching, and `senders.normalized_address`:
 * - AOSP `insert-address-token` MMS placeholders normalize to `""`.
 * - Phone numbers are normalized to ITU-T E.164 (`+<countryCode><subscriberDigits>`), rejecting
 *   invalid `+0` country codes, stripping formatting punctuation / Unicode bidi controls, and
 *   stripping redundant domestic trunk `0` after `+<defaultCountryCallingCode>` or
 *   `00<defaultCountryCallingCode>`.
 * - Short codes (`<= 6` digits without `+`, e.g., `1909`, `121`, `181`, and `7`–`8`-digit Indian
 *   `5`-series shortcodes such as `5676789` / `57575888`) are preserved verbatim.
 * - Indian `1800` and `1860` toll-free / shared-cost numbers (`10`–`11` digits) and `091` + `10`
 *   subscriber-digit strings normalize to `+91...`.
 * - Alphanumeric & TRAI sender headers (e.g., `vm-hdfcbk-t` -> `VM-HDFCBK-T`) are normalized to
 *   NFC, whitespace-collapsed, and uppercased in `Locale.ROOT`.
 * - Email addresses (`user@domain`) are normalized to NFC and lowercased in `Locale.ROOT`.
 */
class SenderAddressNormalizer(
    private val defaultCountryCallingCode: String = DEFAULT_COUNTRY_CALLING_CODE,
) {
    init {
        require(
            defaultCountryCallingCode.isNotEmpty() &&
                defaultCountryCallingCode[0] in '1'..'9' &&
                defaultCountryCallingCode.all { it in '0'..'9' },
        ) {
            "defaultCountryCallingCode must consist of ASCII digits starting with 1..9"
        }
    }

    fun normalize(rawAddress: String?): String {
        if (rawAddress.isNullOrBlank()) {
            return ""
        }

        val stripped =
            if (UnicodeNfcFastPath.isAscii(rawAddress)) {
                rawAddress.trim()
            } else {
                val nfc = Normalizer.normalize(rawAddress, Normalizer.Form.NFC)
                stripFormattingAndBidiControls(nfc).trim()
            }
        if (stripped.isEmpty()) {
            return ""
        }

        // AOSP PduPersister placeholder on outgoing M-Send.req From headers
        if (stripped.equals(AOSP_INSERT_ADDRESS_TOKEN, ignoreCase = true)) {
            return ""
        }

        // Email address (MMS email gateway or RCS/email bridge)
        if ('@' in stripped) {
            return stripped.lowercase(Locale.ROOT)
        }

        // Alphanumeric / TRAI sender header (e.g., VM-HDFCBK-T, JD-ZOMATO-S)
        if (stripped.any { it.isLetter() }) {
            return stripped
                .replace(WHITESPACE_REGEX, " ")
                .uppercase(Locale.ROOT)
        }

        return normalizePhoneNumber(stripped)
    }

    /**
     * Builds deterministic candidate thread keys for matching persisted triage or notification
     * metadata against a Telephony thread or sender address.
     *
     * Key ordering is preserved via a linked set:
     * 1. `thread:<threadId>` when [threadId] is positive.
     * 2. `sender:<groupingKey>` from [normalizeForGrouping] when sender keys are included.
     * 3. `sender:<canonicalKey>` from [normalize] when non-empty.
     * 4. `sender:<lowercase>` when [includeLowercaseRawSender] is enabled.
     */
    fun buildCandidateThreadKeys(
        threadId: Long,
        senderAddress: String,
        includeSenderKeysWithThreadId: Boolean = false,
        includeLowercaseRawSender: Boolean = false,
    ): List<String> {
        if (threadId > 0L && !includeSenderKeysWithThreadId) {
            return listOf("thread:$threadId")
        }
        val trimmed = senderAddress.trim()
        if (threadId <= 0L && trimmed.isEmpty()) {
            return emptyList()
        }
        return buildSet {
            if (threadId > 0L) {
                add("thread:$threadId")
            }
            if (trimmed.isNotEmpty()) {
                val groupingKey = normalizeForGrouping(trimmed)
                if (groupingKey.isNotEmpty() && groupingKey != DEFAULT_GROUPING_BLANK_FALLBACK) {
                    add("sender:$groupingKey")
                }
                val canonicalKey = normalize(trimmed)
                if (canonicalKey.isNotEmpty()) {
                    add("sender:$canonicalKey")
                }
                if (includeLowercaseRawSender) {
                    add("sender:${trimmed.lowercase(Locale.ROOT)}")
                }
            }
        }.toList()
    }

    private fun normalizePhoneNumber(input: String): String {
        var cleaned =
            buildString(input.length) {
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

        // Explicit '+' prefix: enforce ITU-T E.164 (country calling codes start with 1..9, never 0)
        if (cleaned.startsWith('+')) {
            val digits = cleaned.substring(1)
            if (!digits.all { it in '0'..'9' }) {
                return if (digits.startsWith('0')) digits else cleaned
            }
            if (digits.startsWith('0')) {
                // Reject invalid '+0' country codes: empty out pure-zero tokens ("+0", "+00") and
                // strip the bogus '+' so trunk/IDD numbers ("+09876543210", "+0091...") normalize cleanly.
                if (digits.all { it == '0' }) {
                    return ""
                }
                cleaned = digits
            } else {
                val strippedTrunk = stripRedundantTrunkZeroAfterCountryCode(digits)
                return if (strippedTrunk.length in 1..MAX_E164_DIGITS) {
                    "+$strippedTrunk"
                } else {
                    strippedTrunk
                }
            }
        }

        // Non-digit symbol remained (e.g. "*123#"): return cleaned representation as-is
        if (!cleaned.all { it in '0'..'9' }) {
            return cleaned
        }

        // International 00-prefixed number (e.g. 00919876543210 or 009109876543210 -> +919876543210)
        if (cleaned.startsWith("00") && cleaned.length > 6) {
            val intlDigits = cleaned.substring(2)
            if (intlDigits.firstOrNull() in '1'..'9') {
                val strippedTrunk = stripRedundantTrunkZeroAfterCountryCode(intlDigits)
                if (strippedTrunk.length in 1..MAX_E164_DIGITS) {
                    return "+$strippedTrunk"
                }
            }
        }

        // Short codes <= 6 digits (e.g. 1909 DND, 121, 139, 181, 182, 56767) must stay untouched
        if (cleaned.length <= SHORT_CODE_MAX_DIGITS) {
            return cleaned
        }

        if (defaultCountryCallingCode == DEFAULT_COUNTRY_CALLING_CODE) {
            // Preserve 7- and 8-digit Indian DoT 5-series VAS/commercial shortcodes verbatim
            if (cleaned.startsWith('5') && cleaned.length in INDIAN_EXTENDED_SHORT_CODE_MIN..INDIAN_EXTENDED_SHORT_CODE_MAX) {
                return cleaned
            }

            // Indian 1800 / 1860 toll-free & shared-cost numbers (bare, trunk-0, 91-, or 091-prefixed)
            extractIndianTollFreeSubscriber(cleaned)?.let { tollFreeSubscriber ->
                return "+$DEFAULT_COUNTRY_CALLING_CODE$tollFreeSubscriber"
            }
        }

        // 10-digit national subscriber number (leading subscriber digit must be 1..9, never trunk 0)
        if (cleaned.length == NATIONAL_SUBSCRIBER_LENGTH && cleaned[0] in '1'..'9') {
            return "+$defaultCountryCallingCode$cleaned"
        }

        // Trunk '0'-prefixed 11-digit national subscriber number (e.g. 09876543210 -> +919876543210)
        if (
            cleaned.length == NATIONAL_SUBSCRIBER_LENGTH + 1 &&
            cleaned[0] == '0' &&
            cleaned[1] in '1'..'9'
        ) {
            return "+$defaultCountryCallingCode${cleaned.substring(1)}"
        }

        // Country-code-prefixed number missing '+' (e.g. 919876543210 -> +919876543210)
        if (
            cleaned.startsWith(defaultCountryCallingCode) &&
            cleaned.length == defaultCountryCallingCode.length + NATIONAL_SUBSCRIBER_LENGTH &&
            cleaned[defaultCountryCallingCode.length] in '1'..'9'
        ) {
            return "+$cleaned"
        }

        // Trunk '0' + country calling code + 10 subscriber digits (e.g. 0919876543210 -> +919876543210)
        val zeroCountryPrefix = "0$defaultCountryCallingCode"
        if (
            cleaned.startsWith(zeroCountryPrefix) &&
            cleaned.length == zeroCountryPrefix.length + NATIONAL_SUBSCRIBER_LENGTH
        ) {
            val subscriber = cleaned.substring(zeroCountryPrefix.length)
            if (subscriber[0] in '1'..'9') {
                return "+$defaultCountryCallingCode$subscriber"
            }
        }

        return cleaned
    }

    private fun stripRedundantTrunkZeroAfterCountryCode(digitsAfterPlusOrIdd: String): String {
        val countryWithTrunkZero = "${defaultCountryCallingCode}0"
        if (!digitsAfterPlusOrIdd.startsWith(countryWithTrunkZero)) {
            return digitsAfterPlusOrIdd
        }
        val subscriber = digitsAfterPlusOrIdd.substring(countryWithTrunkZero.length)
        return if (
            subscriber.length >= MIN_SUBSCRIBER_AFTER_TRUNK_STRIP &&
            subscriber[0] in '1'..'9' &&
            defaultCountryCallingCode.length + subscriber.length <= MAX_E164_DIGITS
        ) {
            "$defaultCountryCallingCode$subscriber"
        } else {
            digitsAfterPlusOrIdd
        }
    }

    private fun extractIndianTollFreeSubscriber(digits: String): String? {
        val candidate =
            when {
                isIndianTollFreeDigits(digits) -> digits
                digits.startsWith("0$DEFAULT_COUNTRY_CALLING_CODE") ->
                    digits.substring(1 + DEFAULT_COUNTRY_CALLING_CODE.length).takeIf(::isIndianTollFreeDigits)
                digits.startsWith(DEFAULT_COUNTRY_CALLING_CODE) ->
                    digits.substring(DEFAULT_COUNTRY_CALLING_CODE.length).takeIf(::isIndianTollFreeDigits)
                digits.startsWith('0') -> digits.substring(1).takeIf(::isIndianTollFreeDigits)
                else -> null
            }
        return candidate
    }

    private fun isIndianTollFreeDigits(digits: String): Boolean =
        (digits.startsWith("1800") || digits.startsWith("1860")) &&
            digits.length in INDIAN_TOLL_FREE_MIN_DIGITS..INDIAN_TOLL_FREE_MAX_DIGITS

    internal fun stripFormattingAndBidiControls(text: String): String {
        var firstControlIndex = -1
        for (i in 0 until text.length) {
            if (isBidiOrZeroWidthControl(text[i])) {
                firstControlIndex = i
                break
            }
        }
        if (firstControlIndex < 0) {
            return text
        }
        return buildString(text.length - 1) {
            append(text, 0, firstControlIndex)
            for (i in firstControlIndex + 1 until text.length) {
                val ch = text[i]
                if (!isBidiOrZeroWidthControl(ch)) {
                    append(ch)
                }
            }
        }
    }

    private fun isBidiOrZeroWidthControl(ch: Char): Boolean =
        ch in '\u200B'..'\u200F' ||
            ch in '\u202A'..'\u202E' ||
            ch in '\u2066'..'\u2069' ||
            ch == '\uFEFF'

    private fun isVisualPhoneSeparator(ch: Char): Boolean =
        ch == ' ' ||
            ch == '\t' ||
            ch == '\u00A0' ||
            ch == '-' ||
            ch == '(' ||
            ch == ')' ||
            ch == '.' ||
            ch == '/'

    companion object {
        /** Default country calling code per `SPEC.md` Section 0 (India first: `+91`). */
        const val DEFAULT_COUNTRY_CALLING_CODE: String = "91"
        const val GROUPING_PHONE_DIGITS: Int = 10
        val DEFAULT: SenderAddressNormalizer = SenderAddressNormalizer()
        private const val DEFAULT_GROUPING_BLANK_FALLBACK: String = "unknown"
        private const val AOSP_INSERT_ADDRESS_TOKEN: String = "insert-address-token"
        private const val SHORT_CODE_MAX_DIGITS: Int = 6
        private const val INDIAN_EXTENDED_SHORT_CODE_MIN: Int = 7
        private const val INDIAN_EXTENDED_SHORT_CODE_MAX: Int = 8
        private const val INDIAN_TOLL_FREE_MIN_DIGITS: Int = 10
        private const val INDIAN_TOLL_FREE_MAX_DIGITS: Int = 11
        private const val MIN_SUBSCRIBER_AFTER_TRUNK_STRIP: Int = 7
        private const val NATIONAL_SUBSCRIBER_LENGTH: Int = 10
        private const val MAX_E164_DIGITS: Int = 15
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Normalizes a sender address for conversation grouping and address matching:
         * trims input, returns [blankFallback] when empty, returns the last [GROUPING_PHONE_DIGITS]
         * digits when at least [GROUPING_PHONE_DIGITS] digits exist and no letters appear, and
         * otherwise uppercases with [Locale.ROOT].
         */
        fun normalizeForGrouping(
            sender: String,
            blankFallback: String = DEFAULT_GROUPING_BLANK_FALLBACK,
        ): String {
            val trimmed = sender.trim()
            if (trimmed.isEmpty()) return blankFallback
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (digitsOnly.length >= GROUPING_PHONE_DIGITS && trimmed.none { it.isLetter() }) {
                digitsOnly.takeLast(GROUPING_PHONE_DIGITS)
            } else {
                trimmed.uppercase(Locale.ROOT)
            }
        }
    }
}
