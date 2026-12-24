package com.mysmsapp.privatesms.intelligence.extractors

import java.util.Locale

enum class ReferenceCodeKind {
    PNR,
    TRACKING,
    UPI_RRN,
}

data class ParsedReferenceCodeMatch(
    val kind: ReferenceCodeKind,
    val code: String,
    val range: IntRange,
    val isSensitive: Boolean = kind == ReferenceCodeKind.UPI_RRN,
)

/**
 * Shared deterministic, offline parser for transactional reference codes in SMS messages:
 * - Labeled 10-digit train PNRs (e.g. IRCTC)
 * - Labeled 6-character alphanumeric flight/booking references
 * - Labeled courier tracking / AWB / shipment IDs
 * - Labeled 12-digit UPI RRN / UTR reference numbers
 *
 * Pre-compiles all patterns once for sub-millisecond extraction with zero network calls and
 * zero logging of message bodies or extracted codes.
 */
object ReferenceCodeExtractor {
    private val PNR_10_DIGIT_REGEX =
        Regex("""(?i)\bpnr(?:\s*(?:no\.?|number|#|:|-))?(?:\s*[:#-])?\s*(\d{10})\b""")

    private val ALPHANUM_PNR_REGEX =
        Regex("""(?i)\b(?:pnr|booking\s*ref(?:erence)?|confirmation)(?:\s*(?:no\.?|code|id|#|:|-))?(?:\s*[:#-])?\s*([A-Z0-9]{6})\b""")

    private val TRACKING_REF_REGEX =
        Regex("""(?i)\b(?:awb|tracking|order|shipment)(?:\s*(?:no\.?|number|id|ref|#|:|-))?(?:\s*[:#-])?\s*([A-Z0-9\-]{6,22})\b""")

    private const val LABELED_RRN_PATTERN =
        """\b(?:upi\s*ref(?:\.?\s*no\.?)?|rrn|ref(?:\.?\s*no\.?)?|utr)\s*[:#-]?[ \t]*(\d{12})\b"""

    private val LABELED_RRN_REGEX = Regex(LABELED_RRN_PATTERN, RegexOption.IGNORE_CASE)
    private val LABELED_RRN_LOWER_REGEX = Regex(LABELED_RRN_PATTERN)

    private val DATE_LIKE_TOKEN_REGEX =
        Regex("""^(?:20\d{2}-\d{2}-\d{2}|\d{2}-\d{2}-20\d{2})$""")

    private val MASKED_ACCOUNT_REGEX =
        Regex("""(?i)^X{2,}\d+$""")

    private val ALPHANUM_PNR_STOP_WORDS: Set<String> =
        setOf(
            "ACCEPT",
            "ACCESS",
            "ACTIVE",
            "ALERTS",
            "AMOUNT",
            "BOOKED",
            "BRANCH",
            "CANCEL",
            "CENTER",
            "CLOSED",
            "CREDIT",
            "DETAIL",
            "EMAILS",
            "EVENTS",
            "FAILED",
            "FLIGHT",
            "ISSUED",
            "MEMBER",
            "MOBILE",
            "NEEDED",
            "NOTICE",
            "NUMBER",
            "OFFICE",
            "ONLINE",
            "OPENED",
            "ORDERS",
            "PLEASE",
            "POLICY",
            "REFUND",
            "REMIND",
            "REPORT",
            "RETURN",
            "SENDER",
            "STATUS",
            "SUBMIT",
            "SYSTEM",
            "TICKET",
            "UPDATE",
            "VERIFY",
        )

    /**
     * Lightweight O(N) cue check used to allow digit-less bodies (such as all-alpha 6-character
     * flight PNRs) to enter extraction while keeping casual messages on the fast bypass path.
     */
    fun mightContainReferenceCode(text: String): Boolean =
        text.contains("pnr", ignoreCase = true) ||
            text.contains("booking", ignoreCase = true) ||
            text.contains("confirmation", ignoreCase = true)

    fun extractTenDigitPnr(text: String): String? =
        PNR_10_DIGIT_REGEX
            .find(text)
            ?.groups
            ?.get(1)
            ?.value

    fun extractAlphanumericPnr(text: String): String? =
        findAlphanumericPnrMatches(text, ALPHANUM_PNR_REGEX, ALPHANUM_PNR_STOP_WORDS).firstOrNull()?.code

    fun extractTrackingRef(text: String): String? =
        findTrackingMatches(text, TRACKING_REF_REGEX, DATE_LIKE_TOKEN_REGEX, MASKED_ACCOUNT_REGEX).firstOrNull()?.code

    fun extractTwelveDigitRrnFromLower(lower: String): String? {
        val minIdx =
            SmsFastTextScanners.minPositiveIndex(
                SmsFastTextScanners.minPositiveIndex(lower.indexOf("ref"), lower.indexOf("rrn")),
                lower.indexOf("utr"),
            )
        if (minIdx < 0) return null
        val start = SmsFastTextScanners.findTokenWindowStart(lower, minIdx, 5)
        return LABELED_RRN_LOWER_REGEX
            .find(lower, start)
            ?.groups
            ?.get(1)
            ?.value
    }

    fun extractFirst(text: String): ParsedReferenceCodeMatch? = findReferenceCodeMatches(text).firstOrNull()

    fun findReferenceCodeMatches(text: String): Sequence<ParsedReferenceCodeMatch> {
        if (text.isBlank()) return emptySequence()
        return sequence {
            yieldAll(findTenDigitPnrMatches(text, PNR_10_DIGIT_REGEX))
            yieldAll(findAlphanumericPnrMatches(text, ALPHANUM_PNR_REGEX, ALPHANUM_PNR_STOP_WORDS))
            yieldAll(findTrackingMatches(text, TRACKING_REF_REGEX, DATE_LIKE_TOKEN_REGEX, MASKED_ACCOUNT_REGEX))
            yieldAll(findUpiRrnMatches(text, LABELED_RRN_REGEX))
        }
    }
}

private fun findTenDigitPnrMatches(
    text: String,
    regex: Regex,
): Sequence<ParsedReferenceCodeMatch> =
    regex.findAll(text).mapNotNull { match ->
        val group = match.groups[1] ?: return@mapNotNull null
        ParsedReferenceCodeMatch(
            kind = ReferenceCodeKind.PNR,
            code = group.value,
            range = group.range,
            isSensitive = false,
        )
    }

private fun findAlphanumericPnrMatches(
    text: String,
    regex: Regex,
    stopWords: Set<String>,
): Sequence<ParsedReferenceCodeMatch> =
    regex.findAll(text).mapNotNull { match ->
        val group = match.groups[1] ?: return@mapNotNull null
        val raw = group.value
        if (!isValidAlphanumericPnr(raw, stopWords)) return@mapNotNull null
        ParsedReferenceCodeMatch(
            kind = ReferenceCodeKind.PNR,
            code = raw.uppercase(Locale.ROOT),
            range = group.range,
            isSensitive = false,
        )
    }

private fun findTrackingMatches(
    text: String,
    regex: Regex,
    dateLikeRegex: Regex,
    maskedAccountRegex: Regex,
): Sequence<ParsedReferenceCodeMatch> =
    regex.findAll(text).mapNotNull { match ->
        val group = match.groups[1] ?: return@mapNotNull null
        val trimmed = group.value.trim('-')
        if (!isValidTrackingRef(trimmed, dateLikeRegex, maskedAccountRegex)) return@mapNotNull null
        val trimOffset = group.value.indexOf(trimmed).coerceAtLeast(0)
        val start = group.range.first + trimOffset
        val end = start + trimmed.length - 1
        ParsedReferenceCodeMatch(
            kind = ReferenceCodeKind.TRACKING,
            code = trimmed.uppercase(Locale.ROOT),
            range = start..end,
            isSensitive = false,
        )
    }

private fun findUpiRrnMatches(
    text: String,
    regex: Regex,
): Sequence<ParsedReferenceCodeMatch> =
    regex.findAll(text).mapNotNull { match ->
        val group = match.groups[1] ?: return@mapNotNull null
        ParsedReferenceCodeMatch(
            kind = ReferenceCodeKind.UPI_RRN,
            code = group.value,
            range = group.range,
            isSensitive = true,
        )
    }

private fun isValidAlphanumericPnr(
    raw: String,
    stopWords: Set<String>,
): Boolean {
    if (raw.length != 6) return false
    val hasLetter = raw.any { it in 'A'..'Z' || it in 'a'..'z' }
    if (!hasLetter) return false
    val hasDigit = raw.any { it in '0'..'9' }
    if (hasDigit) return true
    // All-letter 6-character booking codes must be uppercase in the source SMS and not a common word.
    if (raw.any { it in 'a'..'z' }) return false
    return raw !in stopWords
}

private fun isValidTrackingRef(
    candidate: String,
    dateLikeRegex: Regex,
    maskedAccountRegex: Regex,
): Boolean {
    if (candidate.length !in 6..22) return false
    if (!candidate.any { it in '0'..'9' }) return false
    if (dateLikeRegex.matches(candidate)) return false
    if (maskedAccountRegex.matches(candidate)) return false
    return true
}
