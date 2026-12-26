package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import java.util.Locale

sealed interface ParsedTrai1909CarrierReply {
    val mentionedNormalizedSenders: Set<String>

    data class Acknowledged(
        val carrierReferenceId: String?,
        override val mentionedNormalizedSenders: Set<String>,
    ) : ParsedTrai1909CarrierReply

    data class Rejected(
        val rejectionReason: String,
        override val mentionedNormalizedSenders: Set<String>,
    ) : ParsedTrai1909CarrierReply
}

data class ParsedTrai1909CarrierAck(
    val carrierReferenceId: String?,
    val mentionedNormalizedSenders: Set<String>,
)

data class Trai1909AckMatchResult(
    val reportId: String,
    val carrierReferenceId: String?,
    val status: Trai1909ReportStatus = Trai1909ReportStatus.ACKNOWLEDGED,
    val failureReason: String? = null,
)

/**
 * 100% offline parser and matcher for incoming carrier acknowledgement SMS messages from TRAI
 * DND short code `1909`.
 */
object Trai1909CarrierAckParser {
    private const val TRAI_SHORT_CODE = "1909"
    private val TRAI_1909_HEADER_REGEX = Regex("^[A-Z0-9]{2}-1909(?:-[PSGT])?$")

    private val REFERENCE_ID_REGEX =
        Regex(
            pattern =
                "(?:reference|ref|complaint|ticket|docket|service\\s+request|request|sr|ack(?:nowledg(?:e|ement))?)" +
                    "\\s*(?:no\\.?|num(?:ber)?|id|#)?\\s*(?:is\\s*)?[:#\\-]?\\s*([A-Z0-9][A-Z0-9\\-/]{4,31})",
            option = RegexOption.IGNORE_CASE,
        )

    private val TRAI_SENDER_HEADER_REGEX =
        Regex("\\b[A-Za-z0-9]{2}-[A-Za-z0-9]{3,11}(?:-[PSGTpsgt])?\\b")

    private val PHONE_CANDIDATE_REGEX =
        Regex("(?<![A-Za-z0-9/\\-])(\\+?\\d[\\d\\s\\-]{8,14}\\d)(?![A-Za-z0-9/\\-])")

    private val REJECTION_PHRASES =
        listOf(
            "invalid format",
            "incorrect format",
            "wrong format",
            "unable to register",
            "could not be registered",
            "could not register",
            "not registered",
            "failed to register",
            "complaint rejected",
            "request rejected",
            "cannot be registered",
        )

    private val STRONG_ACK_PHRASES =
        listOf(
            "complaint has been registered",
            "complaint is registered",
            "complaint registered",
            "report has been registered",
            "report registered",
            "ucc complaint",
            "dnd complaint",
            "service request",
            "has been logged",
            "has been acknowledged",
            "acknowledged",
        )

    private val ACK_KEYWORDS =
        listOf(
            "registered",
            "acknowledged",
            "received",
            "logged",
            "submitted",
            "accepted",
            "complaint",
            "ucc",
            "dnd",
            "spam report",
        )

    fun isTrai1909Sender(
        senderAddress: String?,
        normalizer: SenderAddressNormalizer = SenderAddressNormalizer(),
    ): Boolean {
        val normalized = normalizer.normalize(senderAddress)
        if (normalized.isEmpty()) return false
        return normalized == TRAI_SHORT_CODE || TRAI_1909_HEADER_REGEX.matches(normalized)
    }

    fun parseCarrierReply(
        body: String?,
        normalizer: SenderAddressNormalizer = SenderAddressNormalizer(),
    ): ParsedTrai1909CarrierReply? {
        val trimmed = body?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val referenceMatch = extractCarrierReferenceMatch(trimmed)
        val bodyWithoutReference =
            if (referenceMatch != null) {
                trimmed.replaceRange(referenceMatch.range, " ")
            } else {
                trimmed
            }

        val matchedRejection = REJECTION_PHRASES.firstOrNull { lower.contains(it) }
        if (matchedRejection != null) {
            val mentionedSenders = extractMentionedNormalizedSenders(bodyWithoutReference, normalizer)
            return ParsedTrai1909CarrierReply.Rejected(
                rejectionReason = matchedRejection.replaceFirstChar { it.titlecase(Locale.ROOT) },
                mentionedNormalizedSenders = mentionedSenders,
            )
        }

        val referenceId = referenceMatch?.value
        val hasAckKeyword = ACK_KEYWORDS.any { lower.contains(it) }
        val hasStrongAckPhrase = STRONG_ACK_PHRASES.any { lower.contains(it) }

        val isAcknowledgement =
            (referenceId != null && hasAckKeyword) || hasStrongAckPhrase
        if (!isAcknowledgement) {
            return null
        }

        val mentionedSenders = extractMentionedNormalizedSenders(bodyWithoutReference, normalizer)
        return ParsedTrai1909CarrierReply.Acknowledged(
            carrierReferenceId = referenceId,
            mentionedNormalizedSenders = mentionedSenders,
        )
    }

    fun parseCarrierAck(
        body: String?,
        normalizer: SenderAddressNormalizer = SenderAddressNormalizer(),
    ): ParsedTrai1909CarrierAck? {
        val ack = parseCarrierReply(body, normalizer) as? ParsedTrai1909CarrierReply.Acknowledged ?: return null
        return ParsedTrai1909CarrierAck(
            carrierReferenceId = ack.carrierReferenceId,
            mentionedNormalizedSenders = ack.mentionedNormalizedSenders,
        )
    }

    private fun extractCarrierReferenceMatch(body: String): MatchGroup? {
        for (match in REFERENCE_ID_REGEX.findAll(body)) {
            val group = match.groups[1] ?: continue
            val cleaned = group.value.trimEnd('.', ',', ';', ':', ')')
            if (cleaned.length >= MIN_REFERENCE_ID_LENGTH && cleaned.any { it.isDigit() }) {
                val endExclusive = group.range.first + cleaned.length
                return MatchGroup(
                    value = cleaned,
                    range = group.range.first until endExclusive,
                )
            }
        }
        return null
    }

    private fun extractMentionedNormalizedSenders(
        bodyWithoutReference: String,
        normalizer: SenderAddressNormalizer,
    ): Set<String> =
        buildSet {
            for (match in TRAI_SENDER_HEADER_REGEX.findAll(bodyWithoutReference)) {
                val token = match.value
                if (!TRAI_1909_HEADER_REGEX.matches(token.uppercase(Locale.ROOT))) {
                    val normalized = normalizer.normalize(token)
                    if (normalized.isNotEmpty()) {
                        add(normalized)
                    }
                }
            }
            for (match in PHONE_CANDIDATE_REGEX.findAll(bodyWithoutReference)) {
                val candidate = match.groupValues[1]
                val digitsOnly = candidate.filter { it.isDigit() }
                if (digitsOnly.length in MIN_PHONE_DIGITS..MAX_PHONE_DIGITS && digitsOnly != TRAI_SHORT_CODE) {
                    val normalized = normalizer.normalize(candidate)
                    if (normalized.isNotEmpty() && normalized != TRAI_SHORT_CODE) {
                        add(normalized)
                    }
                }
            }
        }

    private const val MIN_REFERENCE_ID_LENGTH = 5
    private const val MIN_PHONE_DIGITS = 10
    private const val MAX_PHONE_DIGITS = 15
}

/**
 * Matches incoming offline 1909 carrier reply SMS messages against recent `QUEUED` rows in
 * `trai_1909_reports` and transitions the matched report to `ACKNOWLEDGED`.
 *
 * Unmatched replies safely leave existing `QUEUED` rows untouched.
 */
data class Trai1909AckMatchConfig(
    val normalizer: SenderAddressNormalizer = SenderAddressNormalizer(),
    val senderMatchWindowMillis: Long = Trai1909CarrierAckMatcher.DEFAULT_SENDER_MATCH_WINDOW_MILLIS,
    val windowFallbackMillis: Long = Trai1909CarrierAckMatcher.DEFAULT_WINDOW_FALLBACK_MILLIS,
)

object Trai1909CarrierAckMatcher {
    const val DEFAULT_SENDER_MATCH_WINDOW_MILLIS: Long = 72L * 60L * 60L * 1000L
    const val DEFAULT_WINDOW_FALLBACK_MILLIS: Long = 24L * 60L * 60L * 1000L
    private const val CLOCK_SKEW_TOLERANCE_MILLIS: Long = 5L * 60L * 1000L

    suspend fun matchAndAcknowledge(
        dao: Trai1909ReportDao,
        senderAddress: String?,
        body: String?,
        receivedAtEpochMillis: Long,
        config: Trai1909AckMatchConfig = Trai1909AckMatchConfig(),
    ): Trai1909AckMatchResult? {
        if (!Trai1909CarrierAckParser.isTrai1909Sender(senderAddress, config.normalizer)) {
            return null
        }
        val parsedReply = Trai1909CarrierAckParser.parseCarrierReply(body, config.normalizer) ?: return null
        val sinceEpochMillis = (receivedAtEpochMillis - config.senderMatchWindowMillis).coerceAtLeast(0L)
        val candidates =
            dao
                .getRecentQueued(sinceEpochMillis = sinceEpochMillis)
                .filter { it.createdAtEpochMillis <= receivedAtEpochMillis + CLOCK_SKEW_TOLERANCE_MILLIS }
        if (candidates.isEmpty()) {
            return null
        }

        val matched =
            findMatchingCandidate(
                candidates = candidates,
                parsedReply = parsedReply,
                rawBody = body.orEmpty(),
                receivedAtEpochMillis = receivedAtEpochMillis,
                windowFallbackMillis = config.windowFallbackMillis,
            ) ?: return null

        return when (parsedReply) {
            is ParsedTrai1909CarrierReply.Acknowledged -> {
                val updatedRows =
                    dao.markAcknowledged(
                        reportId = matched.reportId,
                        carrierReferenceId = parsedReply.carrierReferenceId,
                        acknowledgedAtEpochMillis = receivedAtEpochMillis,
                    )
                if (updatedRows > 0) {
                    Trai1909AckMatchResult(
                        reportId = matched.reportId,
                        carrierReferenceId = parsedReply.carrierReferenceId,
                        status = Trai1909ReportStatus.ACKNOWLEDGED,
                    )
                } else {
                    null
                }
            }

            is ParsedTrai1909CarrierReply.Rejected -> {
                val updatedRows =
                    dao.markFailed(
                        reportId = matched.reportId,
                        failureReason = parsedReply.rejectionReason,
                        updatedAtEpochMillis = receivedAtEpochMillis,
                    )
                if (updatedRows > 0) {
                    Trai1909AckMatchResult(
                        reportId = matched.reportId,
                        carrierReferenceId = null,
                        status = Trai1909ReportStatus.FAILED,
                        failureReason = parsedReply.rejectionReason,
                    )
                } else {
                    null
                }
            }
        }
    }

    private fun findMatchingCandidate(
        candidates: List<Trai1909ReportEntity>,
        parsedReply: ParsedTrai1909CarrierReply,
        rawBody: String,
        receivedAtEpochMillis: Long,
        windowFallbackMillis: Long,
    ): Trai1909ReportEntity? {
        if (parsedReply.mentionedNormalizedSenders.isNotEmpty()) {
            val senderMatch =
                candidates.firstOrNull { report ->
                    report.normalizedSender.isNotEmpty() &&
                        report.normalizedSender in parsedReply.mentionedNormalizedSenders
                }
            if (senderMatch != null) {
                return senderMatch
            }
            // Reply explicitly named another sender that does not match any queued report.
            return null
        }

        // Check direct case-insensitive token match for non-standard alphanumeric sender labels.
        val bodyUpper = rawBody.uppercase(Locale.ROOT)
        val directSenderMatch =
            candidates.firstOrNull { report ->
                val senderToken = report.normalizedSender.ifBlank { report.senderAddress.trim().uppercase(Locale.ROOT) }
                senderToken.length >= MIN_DIRECT_SENDER_TOKEN_LENGTH && bodyUpper.contains(senderToken)
            }
        if (directSenderMatch != null) {
            return directSenderMatch
        }

        // Fallback to recent complaint window when carrier rejected the complaint without naming a
        // conflicting sender, or acknowledged it with a reference ID.
        val allowWindowFallback =
            when (parsedReply) {
                is ParsedTrai1909CarrierReply.Acknowledged -> parsedReply.carrierReferenceId != null
                is ParsedTrai1909CarrierReply.Rejected -> true
            }
        if (!allowWindowFallback) {
            return null
        }
        val fallbackCutoff = (receivedAtEpochMillis - windowFallbackMillis).coerceAtLeast(0L)
        return candidates.firstOrNull { it.createdAtEpochMillis >= fallbackCutoff }
    }

    private const val MIN_DIRECT_SENDER_TOKEN_LENGTH = 4
}
