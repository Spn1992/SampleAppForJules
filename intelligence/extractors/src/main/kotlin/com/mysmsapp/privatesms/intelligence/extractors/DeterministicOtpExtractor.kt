package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.ExtractedOtp
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale

/**
 * Deterministic, strictly on-device OTP extractor for 4 to 8 character numeric and alphanumeric
 * verification codes in English and Indian SMS formats.
 *
 * Guardrails:
 * - Zero false positives on INR amounts, dates, 10-digit phone numbers, masked account/card digits,
 *   10-digit PNRs, and 12-digit UPI RRNs.
 * - Deduplicates strictly by [IncomingSms.messageId].
 * - Never logs raw SMS bodies or extracted OTP codes.
 */
class DeterministicOtpExtractor : SmartCardExtractorBoundary {

    override val moduleStatus: ExtractorKind = ExtractorKind.OTP

    fun extract(
        sms: IncomingSms,
        rawSmsRowId: Long? = null,
        validityWindowMs: Long = DEFAULT_OTP_WINDOW_MS,
    ): ExtractedOtp? {
        val body = sms.body
        if (body.isBlank() || !OTP_CONTEXT_REGEX.containsMatchIn(body)) {
            return null
        }

        // Mask out known non-OTP numeric/alphanumeric sequences BEFORE searching for the OTP token.
        val sanitized = maskFalsePositiveSpans(body)

        val candidateCode = extractFromContextualPatterns(sanitized)
            ?: extractFallbackStandaloneToken(sanitized)
            ?: return null

        val serviceName = resolveServiceName(sms.sender, body)
        val receivedAt = sms.timestampEpochMs
        return ExtractedOtp(
            messageId = sms.messageId,
            rawSmsRowId = rawSmsRowId,
            senderAddress = sms.sender,
            serviceName = serviceName,
            code = candidateCode,
            formattedCode = formatOtpCode(candidateCode),
            receivedAtEpochMs = receivedAt,
            expiresAtEpochMs = receivedAt + validityWindowMs,
        )
    }

    fun extractRecentDeduplicated(
        messages: List<IncomingSms>,
        nowEpochMs: Long,
        windowMs: Long = DEFAULT_OTP_WINDOW_MS,
        rawRowIdByMessageId: Map<String, Long> = emptyMap(),
    ): List<ExtractedOtp> {
        val seenMessageIds = HashSet<String>()
        val results = ArrayList<ExtractedOtp>()
        val cutoff = nowEpochMs - windowMs

        for (sms in messages.sortedByDescending { it.timestampEpochMs }) {
            if (sms.timestampEpochMs < cutoff) continue
            if (!seenMessageIds.add(sms.messageId)) continue
            val extracted = extract(
                sms = sms,
                rawSmsRowId = rawRowIdByMessageId[sms.messageId],
                validityWindowMs = windowMs,
            )
            if (extracted != null && extracted.isActiveAt(nowEpochMs)) {
                results += extracted
            }
        }
        return results
    }

    private fun maskFalsePositiveSpans(body: String): String {
        var result = body
        // 1. INR / currency amounts (e.g. Rs. 1,450.00, INR 482910, ₹5000, Rs 25000)
        result = AMOUNT_SPAN_REGEX.replace(result, " <AMT> ")
        // 2. Masked account / card digits (e.g. XX4821, A/c *1234, Card ending 9012, XXXXXX1234)
        result = ACCOUNT_MASK_SPAN_REGEX.replace(result, " <ACCT> ")
        // 3. Dates & timestamps (e.g. 18-12-2026, 18/12/26, 10:14:30, 18 Dec 2026)
        result = DATE_TIME_SPAN_REGEX.replace(result, " <DATE> ")
        // 4. PNR & RRN / UTR / UMN references (10-digit PNRs, 12-digit RRNs)
        result = PNR_RRN_SPAN_REGEX.replace(result, " <REF> ")
        // 5. Phone / toll-free numbers (+91 98201 44120, 9820144120, 1800-123-4567, 022-12345678)
        result = PHONE_SPAN_REGEX.replace(result, " <PHONE> ")
        // 6. URLs (never pull codes from URL query params or slugs)
        result = URL_SPAN_REGEX.replace(result, " <URL> ")
        return result
    }

    private fun extractFromContextualPatterns(sanitized: String): String? {
        for (regex in CONTEXTUAL_OTP_PATTERNS) {
            val match = regex.find(sanitized) ?: continue
            val raw = match.groupValues.getOrNull(1)?.replace("-", "")?.replace(" ", "")?.trim()
                ?: continue
            if (isValidOtpToken(raw)) {
                return raw
            }
        }
        return null
    }

    private fun extractFallbackStandaloneToken(sanitized: String): String? {
        for (match in STANDALONE_NUMERIC_TOKEN_REGEX.findAll(sanitized)) {
            val token = match.groupValues[1]
            if (isValidOtpToken(token)) {
                return token
            }
        }
        return null
    }

    private fun isValidOtpToken(token: String): Boolean {
        if (token.length !in 4..8) return false
        // Must contain at least one digit (reject pure English words like "code", "login", "bank")
        if (token.none { it.isDigit() }) return false
        // Reject obvious 4-digit calendar years (1990..2099)
        if (token.length == 4 && token.all { it.isDigit() }) {
            val year = token.toIntOrNull()
            if (year != null && year in 1990..2099) return false
        }
        // Only allow ASCII letters and digits
        return token.all { it.isDigit() || (it in 'A'..'Z') || (it in 'a'..'z') }
    }

    internal fun resolveServiceName(sender: String, body: String): String {
        val header = TraiHeaderParser.parse(sender)
        val entity = header.principalEntityCode?.uppercase(Locale.ROOT)
        if (entity != null) {
            KNOWN_ENTITIES[entity]?.let { return it }
            KNOWN_ENTITIES.entries.firstOrNull { entity.contains(it.key) }?.let { return it.value }
        }
        val bodyUpper = body.uppercase(Locale.ROOT)
        KNOWN_BODY_BRANDS.entries.firstOrNull { bodyUpper.contains(it.key) }?.let { return it.value }
        return entity ?: sender.ifBlank { "Verification" }
    }

    companion object {
        const val DEFAULT_OTP_WINDOW_MS: Long = 10L * 60L * 1_000L

        private val OTP_CONTEXT_REGEX = Regex(
            """\b(?:otp|one[\s-]?time[\s-]?(?:password|passcode|pin|code)|verification\s+code|security\s+code|auth(?:entication)?\s+code|login\s+code|passcode|is\s+your\s+(?:code|pin)|do\s+not\s+share|never\s+share\s+(?:this|your)\s+(?:otp|code)|valid\s+for\s+\d+\s*(?:min|sec))\b""",
            RegexOption.IGNORE_CASE,
        )

        private val AMOUNT_SPAN_REGEX = Regex(
            """(?:(?:rs\.?|inr|₹)\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?|\b[0-9][0-9,]*(?:\.[0-9]{1,2})?\s*(?:rs\.?|inr)\b)""",
            RegexOption.IGNORE_CASE,
        )

        private val ACCOUNT_MASK_SPAN_REGEX = Regex(
            """(?:\b(?:a/c|acct|account|card|ending(?:\s+with)?|ending\s+in)\s*(?:no\.?\s*)?(?:xx+|x+|\*+)?\s*\d{3,6}\b|\b(?:x{2,}|\*{2,})\d{3,6}\b)""",
            RegexOption.IGNORE_CASE,
        )

        private val DATE_TIME_SPAN_REGEX = Regex(
            """(?:\b\d{1,2}[-/]\d{1,2}[-/]\d{2,4}\b|\b\d{4}[-/]\d{1,2}[-/]\d{1,2}\b|\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*(?:am|pm))?\b|\b\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\s+\d{2,4}\b)""",
            RegexOption.IGNORE_CASE,
        )

        private val PNR_RRN_SPAN_REGEX = Regex(
            """(?:\b(?:pnr|rrn|utr|umn|ref(?:erence)?\s*(?:no\.?|id)?|txn\s*id|order\s*id|awb)\s*[:#-]?\s*[a-z0-9]{6,20}\b|\b\d{10,16}\b)""",
            RegexOption.IGNORE_CASE,
        )

        private val PHONE_SPAN_REGEX = Regex(
            """(?:\+91[\s-]?\d{5}[\s-]?\d{5}|\+91[\s-]?\d{10}|\b1800[\s-]?\d{3,4}[\s-]?\d{3,4}\b|\b0\d{2,4}[\s-]?\d{6,8}\b|\b[6-9]\d{4}[\s-]\d{5}\b)""",
        )

        private val URL_SPAN_REGEX = Regex(
            """https?://\S+|\b(?:www\.|bit\.ly/|tinyurl\.com/|rb\.gy/)\S+""",
            RegexOption.IGNORE_CASE,
        )

        private val CONTEXTUAL_OTP_PATTERNS = listOf(
            // "OTP is 482910", "OTP: 482-910", "verification code is G-482910"
            Regex(
                """\b(?:otp|one[\s-]?time[\s-]?(?:password|passcode|code)|verification\s+code|security\s+code|login\s+code|auth(?:entication)?\s+code|passcode)\s*(?:is|:|-|for\b[^0-9A-Za-z]{0,20})?\s*(?:is\s+)?([0-9]{4,8}|[0-9]{3}[\s-][0-9]{3}|[A-Za-z0-9]{4,8})\b""",
                RegexOption.IGNORE_CASE,
            ),
            // "482910 is your OTP / verification code / one time password"
            Regex(
                """\b([0-9]{4,8}|[0-9]{3}[\s-][0-9]{3}|[A-Za-z0-9]{4,8})\s+is\s+(?:your|the)\s+(?:[a-z]+\s+){0,3}(?:otp|one[\s-]?time[\s-]?(?:password|passcode|code)|verification\s+code|security\s+code|code|pin)\b""",
                RegexOption.IGNORE_CASE,
            ),
            // "Use 482910 to verify / complete / login"
            Regex(
                """\buse\s+(?:code\s+|otp\s+)?([0-9]{4,8}|[A-Za-z0-9]{4,8})\s+(?:as\s+your|to\s+(?:verify|login|log\s+in|complete|confirm|authenticate))\b""",
                RegexOption.IGNORE_CASE,
            ),
            // "G-482910 is your Google verification code"
            Regex(
                """\b[A-Z]-([0-9]{4,8})\b""",
            ),
        )

        private val STANDALONE_NUMERIC_TOKEN_REGEX = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

        private val KNOWN_ENTITIES = mapOf(
            "HDFCBK" to "HDFC Bank",
            "SBIINB" to "SBI",
            "SBIPSG" to "SBI",
            "SBMSMS" to "SBI",
            "ICICIB" to "ICICI Bank",
            "AXISBK" to "Axis Bank",
            "KOTAKB" to "Kotak Bank",
            "AIRTEL" to "Airtel",
            "JIOINF" to "Jio",
            "JIOPAY" to "JioPay",
            "PAYTMB" to "Paytm",
            "PHONEP" to "PhonePe",
            "GPAYIN" to "Google Pay",
            "GOOGLE" to "Google",
            "AMAZON" to "Amazon",
            "FLPKRT" to "Flipkart",
            "ZOMATO" to "Zomato",
            "SWIGGY" to "Swiggy",
            "IRCTCR" to "IRCTC",
            "UIDAI" to "Aadhaar",
            "EPFOHO" to "EPFO",
        )

        private val KNOWN_BODY_BRANDS = linkedMapOf(
            "HDFC BANK" to "HDFC Bank",
            "SBI" to "SBI",
            "ICICI BANK" to "ICICI Bank",
            "AXIS BANK" to "Axis Bank",
            "KOTAK" to "Kotak Bank",
            "AIRTEL" to "Airtel",
            "AMAZON" to "Amazon",
            "FLIPKART" to "Flipkart",
            "SWIGGY" to "Swiggy",
            "ZOMATO" to "Zomato",
            "IRCTC" to "IRCTC",
            "AADHAAR" to "Aadhaar",
            "GOOGLE" to "Google",
            "PAYTM" to "Paytm",
            "PHONEPE" to "PhonePe",
        )

        fun formatOtpCode(code: String): String {
            return if (code.length == 6 && code.all { it.isDigit() }) {
                "${code.substring(0, 3)} ${code.substring(3)}"
            } else {
                code
            }
        }
    }
}
