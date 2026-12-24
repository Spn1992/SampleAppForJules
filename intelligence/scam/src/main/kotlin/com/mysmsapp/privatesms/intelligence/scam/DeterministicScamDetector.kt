package com.mysmsapp.privatesms.intelligence.scam

import com.mysmsapp.privatesms.core.common.SmsInlineQuoteParser
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic, strictly offline multi-signal scam detector (`SPEC.md` Section 4.9).
 *
 * Detects:
 * 1. Personal-number impersonation of banks, KYC, utilities, couriers, and government agencies.
 * 2. TRAI header-content mismatch (e.g. `-P` or `140`-series promotional sender claiming urgent bank/KYC freeze).
 * 3. Risky URLs (URL shorteners, raw IP literals, `@` userinfo spoofing, punycode `xn--` / non-ASCII lookalikes, insecure `http://`, `.apk`).
 * 4. Urgency/coercion threats (disconnection tonight, account blocked today, immediate KYC).
 *
 * Pre-compiled regexes guarantee sub-millisecond evaluation (< 20 ms budget) with zero network
 * access and zero PII logging.
 */
@Singleton
class DeterministicScamDetector
    @Inject
    constructor() : ScamSignalBoundary {
        override val moduleStatus: ScamSignalSeverity = ScamSignalSeverity.HIGH

        @Suppress("LongMethod", "CyclomaticComplexMethod", "ComplexCondition")
        override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
            val sender = input.sender.trim()
            val body = SmsInlineQuoteParser.stripInlineQuotePrefix(input.body).trim()
            if (body.length < MIN_BODY_LENGTH) {
                return ScamEvaluationResult(
                    severity = ScamSignalSeverity.NONE,
                    score = 0,
                    signals = emptyList(),
                    summaryReason = null,
                )
            }

            val lowerBody = body.lowercase(Locale.ROOT)
            val hits = mutableListOf<ScamSignalHit>()

            val parsedHeader = TraiHeaderParser.parse(sender)
            val isPersonalNumber = parsedHeader.senderKind == SenderKind.PERSONAL_NUMBER
            val isPromoHeader = isPromotionalTraiHeader(parsedHeader)
            val isOfficialTransactionalHeader = isOfficialNonPromoHeader(parsedHeader)
            val isVerifiedTraiUrlHeader = isVerifiedTraiServiceHeader(parsedHeader)
            val hasInstitutionLure = INSTITUTION_IMPERSONATION_REGEX.containsMatchIn(lowerBody)
            val hasUrgencyThreat = URGENCY_THREAT_REGEX.containsMatchIn(lowerBody)

            if (isPersonalNumber && hasInstitutionLure) {
                hits +=
                    ScamSignalHit(
                        type = ScamSignalType.PERSONAL_NUMBER_IMPERSONATION,
                        weight = WEIGHT_PERSONAL_IMPERSONATION,
                        reason = "Personal phone number claiming to be a bank, utility, courier, or government service.",
                    )
            }

            if (isPromoHeader && (hasInstitutionLure || hasUrgencyThreat)) {
                hits +=
                    ScamSignalHit(
                        type = ScamSignalType.HEADER_CONTENT_MISMATCH,
                        weight = WEIGHT_HEADER_MISMATCH,
                        reason = "Promotional (-P or 140-series) sender sending an urgent bank, KYC, or account-suspension notice.",
                    )
            } else if (!isPersonalNumber && !isOfficialTransactionalHeader && hasInstitutionLure && hasUrgencyThreat) {
                hits +=
                    ScamSignalHit(
                        type = ScamSignalType.HEADER_CONTENT_MISMATCH,
                        weight = WEIGHT_HEADER_MISMATCH,
                        reason = "Unverified sender header claiming urgent institutional action.",
                    )
            }

            evaluateUrls(lowerBody, isVerifiedTraiUrlHeader, hits)

            if (hasUrgencyThreat && (isPersonalNumber || isPromoHeader || hits.isNotEmpty())) {
                hits +=
                    ScamSignalHit(
                        type = ScamSignalType.URGENCY_COERCION_THREAT,
                        weight = WEIGHT_URGENCY_THREAT,
                        reason = "Uses urgent suspension, disconnection, or immediate verification pressure.",
                    )
            }

            val totalScore = hits.sumOf { it.weight }
            val severity =
                when {
                    totalScore >= HIGH_THRESHOLD -> ScamSignalSeverity.HIGH
                    totalScore >= MEDIUM_THRESHOLD -> ScamSignalSeverity.MEDIUM
                    totalScore > 0 -> ScamSignalSeverity.LOW
                    else -> ScamSignalSeverity.NONE
                }

            val summary =
                if (severity == ScamSignalSeverity.HIGH || severity == ScamSignalSeverity.MEDIUM) {
                    hits.maxByOrNull { it.weight }?.reason
                } else {
                    null
                }

            return ScamEvaluationResult(
                severity = severity,
                score = totalScore,
                signals = hits,
                summaryReason = summary,
            )
        }

        @Suppress("LongMethod", "CyclomaticComplexMethod")
        private fun evaluateUrls(
            lowerBody: String,
            isOfficialTransactionalHeader: Boolean,
            hits: MutableList<ScamSignalHit>,
        ) {
            val urls = URL_REGEX.findAll(lowerBody).map { it.value }.toList()
            if (urls.isEmpty()) return

            var addedShortener = false
            var addedIp = false
            var addedPunycode = false
            var addedUserinfoSpoof = false
            var addedHttp = false
            var addedApk = false

            for (rawUrl in urls) {
                val url = trimTrailingUrlPunctuation(rawUrl)
                val parsedHost = parseUrlHost(url)
                val host = parsedHost.host
                if (!addedApk && APK_URL_REGEX.containsMatchIn(url)) {
                    addedApk = true
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_APK_DOWNLOAD,
                            weight = WEIGHT_APK_URL,
                            reason = "Contains a direct Android .apk download link.",
                        )
                }
                if (!addedUserinfoSpoof && parsedHost.hasUserinfo) {
                    addedUserinfoSpoof = true
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_USERINFO_SPOOF,
                            weight = WEIGHT_USERINFO_SPOOF_URL,
                            reason = "Uses @ userinfo in a URL to disguise the real destination domain.",
                        )
                }
                if (!addedIp && IP_HOST_REGEX.matches(host)) {
                    addedIp = true
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_IP_LITERAL,
                            weight = WEIGHT_IP_URL,
                            reason = "Links directly to a raw IP address instead of a verified domain.",
                        )
                }
                if (!addedPunycode && isPunycodeOrNonAsciiHost(host)) {
                    addedPunycode = true
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_PUNYCODE,
                            weight = WEIGHT_PUNYCODE_URL,
                            reason = "Uses a punycode (xn--) or non-ASCII lookalike domain commonly abused for phishing.",
                        )
                }
                if (!addedShortener && SHORTENER_DOMAINS.any { host == it || host.endsWith(".$it") }) {
                    addedShortener = true
                    val weight =
                        if (isOfficialTransactionalHeader) {
                            WEIGHT_SHORTENER_TRUSTED_HEADER
                        } else {
                            WEIGHT_SHORTENER_URL
                        }
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_SHORTENER,
                            weight = weight,
                            reason = "Uses a shortened URL that hides the final destination.",
                        )
                }
                if (!addedHttp && url.startsWith("http://") && !isOfficialTransactionalHeader) {
                    addedHttp = true
                    hits +=
                        ScamSignalHit(
                            type = ScamSignalType.RISKY_URL_INSECURE_HTTP,
                            weight = WEIGHT_HTTP_URL,
                            reason = "Contains an unencrypted http:// link from an unverified sender.",
                        )
                }
            }
        }

        private fun isPromotionalTraiHeader(header: TraiHeaderInfo): Boolean =
            header.suffix == TraiSuffix.P || header.senderKind == SenderKind.PROMO_NUMERIC_140

        private fun isOfficialNonPromoHeader(header: TraiHeaderInfo): Boolean =
            header.senderKind == SenderKind.SERVICE_NUMERIC_160 ||
                (
                    header.senderKind == SenderKind.DLT_HEADER &&
                        header.operatorCirclePrefix != null &&
                        header.suffix != TraiSuffix.P
                )

        private fun isVerifiedTraiServiceHeader(header: TraiHeaderInfo): Boolean =
            header.senderKind == SenderKind.SERVICE_NUMERIC_160 ||
                (
                    header.senderKind == SenderKind.DLT_HEADER &&
                        header.operatorCirclePrefix != null &&
                        (
                            header.suffix == TraiSuffix.T ||
                                header.suffix == TraiSuffix.S ||
                                header.suffix == TraiSuffix.G
                        )
                )

        private fun trimTrailingUrlPunctuation(rawUrl: String): String = rawUrl.trimEnd { it in TRAILING_URL_PUNCTUATION }

        private fun parseUrlHost(url: String): ParsedUrlHost {
            val withoutScheme =
                url
                    .removePrefix("https://")
                    .removePrefix("http://")
            val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            val hasUserinfo = '@' in authority
            val hostPort = if (hasUserinfo) authority.substringAfterLast('@') else authority
            val host = hostPort.substringBefore(':').lowercase(Locale.ROOT)
            return ParsedUrlHost(host = host, hasUserinfo = hasUserinfo)
        }

        private fun isPunycodeOrNonAsciiHost(host: String): Boolean = host.contains("xn--") || host.any { it.code > MAX_ASCII_CODE }

        private data class ParsedUrlHost(
            val host: String,
            val hasUserinfo: Boolean,
        )

        companion object {
            private const val MIN_BODY_LENGTH = 10
            private const val HIGH_THRESHOLD = 65
            private const val MEDIUM_THRESHOLD = 40
            private const val MAX_ASCII_CODE = 0x7F
            private const val TRAILING_URL_PUNCTUATION = ".,;:!?'\"`)]}\u201D\u2019\u201C\u2018\u00BB\u203A\u2026\u0964\u0965\u3002\u3001"

            private const val WEIGHT_PERSONAL_IMPERSONATION = 45
            private const val WEIGHT_HEADER_MISMATCH = 40
            private const val WEIGHT_APK_URL = 70
            private const val WEIGHT_IP_URL = 55
            private const val WEIGHT_PUNYCODE_URL = 55
            private const val WEIGHT_USERINFO_SPOOF_URL = 55
            private const val WEIGHT_SHORTENER_URL = 35
            private const val WEIGHT_SHORTENER_TRUSTED_HEADER = 15
            private const val WEIGHT_HTTP_URL = 25
            private const val WEIGHT_URGENCY_THREAT = 30

            private val URL_REGEX =
                Regex(
                    """\b(?:https?://|www\.)[^\s<>()]+|\b(?:bit\.ly|tinyurl\.com|t\.co|rb\.gy|cutt\.ly|shorturl\.at|is\.gd|rebrand\.ly|ow\.ly|goo\.gl)/[^\s<>()]+""",
                    RegexOption.IGNORE_CASE,
                )
            private val IP_HOST_REGEX = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$""")
            private val APK_URL_REGEX = Regex("""\.apk(?:[?#]|$)""", RegexOption.IGNORE_CASE)

            private val SHORTENER_DOMAINS =
                setOf(
                    "bit.ly",
                    "tinyurl.com",
                    "t.co",
                    "rb.gy",
                    "cutt.ly",
                    "shorturl.at",
                    "is.gd",
                    "rebrand.ly",
                    "ow.ly",
                    "goo.gl",
                )

            private val INSTITUTION_IMPERSONATION_REGEX =
                Regex(
                    """\b(?:kyc|pan\s*card|aadhaar|aadhar|sbi|hdfc|icici|axis\s*bank|kotak|yono|rbi|income\s*tax|electricity\s*(?:bill|power|board)|power\s*disconnection|customs|india\s*post|dhl|fedex|courier\s*held|bank\s*account|netbanking|debit\s*card|credit\s*card|upi\s*(?:id|pin|account)|e-challan|challan|fastag)\b""",
                    RegexOption.IGNORE_CASE,
                )

            private val URGENCY_THREAT_REGEX =
                Regex(
                    """\b(?:will\s+be\s+(?:blocked|suspended|disconnected|deactivated|frozen|closed)|update\s+(?:your\s+)?(?:kyc|pan)|verify\s+(?:your\s+)?(?:kyc|account|pan)\s+(?:now|today|immediately|within)|disconnected\s+tonight|blocked\s+today|avoid\s+(?:suspension|disconnection|blocking)|click\s+(?:here|the\s+link)\s+immediately|urgent\s+action\s+required)\b""",
                    RegexOption.IGNORE_CASE,
                )
        }
    }
