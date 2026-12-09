package com.mysmsapp.privatesms.intelligence.scam

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale

enum class ScamSignalCode(val displayLabel: String) {
    PERSONAL_NUMBER_IMPERSONATION("Personal number impersonating an institution"),
    PROMOTIONAL_HEADER_MISMATCH("Promotional (-P) header carrying banking or OTP text"),
    OTP_FROM_PERSONAL_NUMBER("OTP or verification code from a personal mobile number"),
    SHORTENED_URL("Shortened URL hiding destination"),
    RAW_IP_URL("Raw IP-address link"),
    PUNYCODE_LOOKALIKE_URL("Punycode / look-alike domain"),
    INSECURE_HTTP_URL("Unencrypted HTTP link"),
    APK_DOWNLOAD_LINK("Direct Android APK download link"),
    URGENCY_OR_THREAT_LANGUAGE("Urgency or account-block threat"),
}

data class ScamSignalHit(
    val code: ScamSignalCode,
    val severityWeight: Int,
    val detail: String,
)

data class ScamAssessment(
    val isSuspicious: Boolean,
    val severity: ScamSignalSeverity,
    val signals: List<ScamSignalHit>,
    val summaryTitle: String,
    val detailedReason: String,
    val extractedUrls: List<String>,
    val isUnknownSender: Boolean,
) {
    fun toPhishingBanner(): PhishingBanner? {
        if (!isSuspicious) return null
        val primaryCode = signals.maxByOrNull { it.severityWeight }?.code?.name?.lowercase(Locale.ROOT)
            ?: "scam_signal"
        return PhishingBanner(
            ruleId = "scam.$primaryCode",
            title = summaryTitle,
            description = detailedReason,
        )
    }
}

/**
 * Deterministic, strictly on-device scam & phishing detector implementing SPEC.md Section 4.9.
 * Zero network access, zero cloud lookups, zero raw SMS logging.
 */
class ScamSignalDetector : ScamSignalBoundary {

    override val moduleStatus: ScamSignalSeverity = ScamSignalSeverity.HIGH

    fun analyze(sms: IncomingSms): ScamAssessment {
        val header = TraiHeaderParser.parse(sms.sender)
        val body = sms.body
        val hits = ArrayList<ScamSignalHit>()

        val isPersonalNumber = header.senderKind == SenderKind.PERSONAL_NUMBER
        val isPromotionalSender = header.suffix == TraiSuffix.P || header.senderKind == SenderKind.PROMO_NUMERIC_140
        val isUnknownSender = !sms.isSavedContact &&
            (isPersonalNumber || header.senderKind == SenderKind.UNKNOWN || isPromotionalSender)

        val claimsInstitution = INSTITUTION_IMPERSONATION_REGEX.containsMatchIn(body)
        val hasOtpText = OTP_TEXT_REGEX.containsMatchIn(body)
        val hasUrgencyThreat = URGENCY_THREAT_REGEX.containsMatchIn(body)

        // 1. Personal 10-digit number claiming to be a bank, KYC, electricity board, courier, or government
        if (isPersonalNumber && !sms.isSavedContact && claimsInstitution) {
            hits += ScamSignalHit(
                code = ScamSignalCode.PERSONAL_NUMBER_IMPERSONATION,
                severityWeight = 45,
                detail = "A personal 10-digit mobile number is claiming to be a bank, KYC desk, utility board, courier, or government agency.",
            )
        }

        // 2. Header/content mismatch: -P sender sending bank/KYC/OTP text OR OTP from personal number
        if (isPromotionalSender && (claimsInstitution || hasOtpText)) {
            hits += ScamSignalHit(
                code = ScamSignalCode.PROMOTIONAL_HEADER_MISMATCH,
                severityWeight = 45,
                detail = "Promotional (-P / 140) sender header cannot legitimately send banking, KYC, or OTP alerts.",
            )
        }
        if (isPersonalNumber && !sms.isSavedContact && hasOtpText) {
            hits += ScamSignalHit(
                code = ScamSignalCode.OTP_FROM_PERSONAL_NUMBER,
                severityWeight = 40,
                detail = "Legitimate OTPs are sent from registered DLT headers, not personal 10-digit mobile numbers.",
            )
        }

        // 3. URL analysis: shortened, IP-address, punycode, http://, APK download
        val urls = extractUrls(body)
        for (url in urls) {
            val lower = url.lowercase(Locale.ROOT)
            val host = extractHost(lower)

            if (SHORTENER_DOMAINS.any { host == it || host.endsWith(".$it") }) {
                hits += ScamSignalHit(
                    code = ScamSignalCode.SHORTENED_URL,
                    severityWeight = 30,
                    detail = "Contains a shortened URL ($host) that hides the real destination.",
                )
            }
            if (IPV4_HOST_REGEX.matches(host)) {
                hits += ScamSignalHit(
                    code = ScamSignalCode.RAW_IP_URL,
                    severityWeight = 45,
                    detail = "Links directly to a raw IP address ($host) instead of an official domain.",
                )
            }
            if (host.contains("xn--")) {
                hits += ScamSignalHit(
                    code = ScamSignalCode.PUNYCODE_LOOKALIKE_URL,
                    severityWeight = 45,
                    detail = "Uses an internationalized punycode domain ($host) often used for look-alike spoofing.",
                )
            }
            if (lower.startsWith("http://")) {
                hits += ScamSignalHit(
                    code = ScamSignalCode.INSECURE_HTTP_URL,
                    severityWeight = 20,
                    detail = "Uses an unencrypted http:// link.",
                )
            }
            if (APK_URL_REGEX.containsMatchIn(lower)) {
                hits += ScamSignalHit(
                    code = ScamSignalCode.APK_DOWNLOAD_LINK,
                    severityWeight = 55,
                    detail = "Links to a direct Android .apk download, a common banking malware vector.",
                )
            }
        }

        // 4. Urgency / threat language
        if (hasUrgencyThreat) {
            hits += ScamSignalHit(
                code = ScamSignalCode.URGENCY_OR_THREAT_LANGUAGE,
                severityWeight = 30,
                detail = "Uses urgent threat or prize language (KYC block, disconnection tonight, or lottery reward).",
            )
        }

        val uniqueHits = hits.distinctBy { it.code }
        val totalWeight = uniqueHits.sumOf { it.severityWeight }

        // Trigger suspicious banner on any high-severity hit (>= 40) or combined signals (>= 45)
        val isSuspicious = totalWeight >= 40
        val severity = when {
            totalWeight >= 75 -> ScamSignalSeverity.CRITICAL
            totalWeight >= 50 -> ScamSignalSeverity.HIGH
            totalWeight >= 40 -> ScamSignalSeverity.MEDIUM
            totalWeight > 0 -> ScamSignalSeverity.LOW
            else -> ScamSignalSeverity.NONE
        }

        val summaryTitle = buildSummaryTitle(uniqueHits, isPersonalNumber, body)
        val detailedReason = if (uniqueHits.isEmpty()) {
            ""
        } else {
            uniqueHits.joinToString(" ") { it.detail }
        }

        return ScamAssessment(
            isSuspicious = isSuspicious,
            severity = severity,
            signals = uniqueHits,
            summaryTitle = summaryTitle,
            detailedReason = detailedReason,
            extractedUrls = urls,
            isUnknownSender = isUnknownSender,
        )
    }

    fun extractUrls(body: String): List<String> {
        return URL_EXTRACTOR_REGEX.findAll(body)
            .map { it.value.trimEnd('.', ',', ';', ')', ']', '!') }
            .distinct()
            .toList()
    }

    private fun extractHost(urlLower: String): String {
        val withoutScheme = urlLower
            .removePrefix("https://")
            .removePrefix("http://")
        return withoutScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
    }

    private fun buildSummaryTitle(
        hits: List<ScamSignalHit>,
        isPersonalNumber: Boolean,
        body: String,
    ): String {
        if (hits.isEmpty()) return ""
        val codes = hits.map { it.code }.toSet()
        return when {
            ScamSignalCode.APK_DOWNLOAD_LINK in codes ->
                "Phishing warning: Suspicious APK download link"
            ScamSignalCode.PERSONAL_NUMBER_IMPERSONATION in codes &&
                body.contains("kyc", ignoreCase = true) ->
                "Phishing warning: Personal number claiming KYC block"
            ScamSignalCode.PERSONAL_NUMBER_IMPERSONATION in codes ->
                "Phishing warning: Personal number impersonating an official institution"
            ScamSignalCode.PROMOTIONAL_HEADER_MISMATCH in codes ->
                "Phishing warning: Promotional (-P) sender carrying banking or OTP text"
            ScamSignalCode.OTP_FROM_PERSONAL_NUMBER in codes ->
                "Phishing warning: OTP sent from personal number"
            ScamSignalCode.RAW_IP_URL in codes || ScamSignalCode.PUNYCODE_LOOKALIKE_URL in codes ->
                "Phishing warning: Suspicious look-alike or IP link"
            ScamSignalCode.SHORTENED_URL in codes && ScamSignalCode.URGENCY_OR_THREAT_LANGUAGE in codes ->
                "Phishing warning: Urgent threat with shortened link"
            isPersonalNumber && ScamSignalCode.URGENCY_OR_THREAT_LANGUAGE in codes ->
                "Phishing warning: Urgent threat from unknown personal number"
            else ->
                "Phishing warning: Suspicious message signals detected"
        }
    }

    companion object {
        private val INSTITUTION_IMPERSONATION_REGEX = Regex(
            """\b(?:sbi|hdfc|icici|axis\s*bank|kotak|pnb|rbi|bank\s+account|netbanking|yono|kyc|pan\s+card|aadhaar|electricity\s+(?:board|bill|power)|bescom|customs|india\s+post|fedex|dhl|income\s+tax|challan|rto)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val OTP_TEXT_REGEX = Regex(
            """\b(?:otp|one[\s-]?time\s+password|verification\s+code|do\s+not\s+share)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val URGENCY_THREAT_REGEX = Regex(
            """\b(?:account\s+(?:will\s+be|has\s+been)\s+(?:blocked|suspended|frozen|deactivated)|kyc\s+(?:expired|expires\s+tonight|pending|blocked|update\s+immediately)|update\s+(?:your\s+)?kyc|electricity\s+(?:will\s+be\s+)?disconnected\s+tonight|power\s+(?:will\s+be\s+)?(?:cut|disconnected)|you\s+(?:have\s+)?won\b|lottery|claim\s+(?:your\s+)?(?:prize|reward)|verify\s+immediately|click\s+now\s+to\s+avoid)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val URL_EXTRACTOR_REGEX = Regex(
            """(?:https?://[^\s<>"]+|\b(?:bit\.ly|tinyurl\.com|t\.co|goo\.gl|rb\.gy|cutt\.ly|is\.gd|shorturl\.at|ow\.ly|rebrand\.ly|tiny\.cc)/[^\s<>"]+|\bwww\.[^\s<>"]+)""",
            RegexOption.IGNORE_CASE,
        )

        private val IPV4_HOST_REGEX = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$""")
        private val APK_URL_REGEX = Regex("""\.apk(?:$|[?#])""", RegexOption.IGNORE_CASE)

        private val SHORTENER_DOMAINS = setOf(
            "bit.ly",
            "tinyurl.com",
            "t.co",
            "goo.gl",
            "rb.gy",
            "cutt.ly",
            "is.gd",
            "shorturl.at",
            "ow.ly",
            "rebrand.ly",
            "tiny.cc",
        )
    }
}
