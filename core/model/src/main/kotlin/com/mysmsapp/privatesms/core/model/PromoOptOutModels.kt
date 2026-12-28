package com.mysmsapp.privatesms.core.model

import java.util.Locale

/**
 * How a user opted out of promotional messages from a sender.
 */
enum class PromoOptOutMode {
    /** User explicitly confirmed sending an outbound `STOP` SMS to a reply-capable sender. */
    STOP_SMS_SENT,

    /** User muted promotional notifications locally (e.g., for one-way alphanumeric senders or non-default SMS role). */
    LOCAL_PROMO_MUTE,
}

/**
 * Local record of a sender's promotional opt-out state.
 */
data class PromoOptOutRecord(
    val normalizedSenderKey: String,
    val rawSender: String,
    val mode: PromoOptOutMode,
    val optedOutAtEpochMillis: Long,
)

/**
 * Classification of whether a promotional sender address can receive an SMS `STOP` reply.
 */
enum class PromoSenderReplyCapability {
    REPLY_CAPABLE_NUMERIC,
    REPLY_CAPABLE_SHORT_CODE,
    ONE_WAY_ALPHANUMERIC,
    UNKNOWN_NON_REPLYABLE,
    ;

    val canSendStopReply: Boolean
        get() = this == REPLY_CAPABLE_NUMERIC || this == REPLY_CAPABLE_SHORT_CODE
}

/**
 * Pure on-device classifier for promotional sender reply capability, opt-out cue detection,
 * and normalized sender key derivation.
 */
object PromoOptOutClassifier {
    const val STOP_SMS_TEXT = "STOP"

    private val PHONE_STRIP_REGEX = Regex("[\\s().-]")
    private val SHORT_CODE_REGEX = Regex("^\\d{3,6}$")
    private val NUMERIC_PHONE_REGEX = Regex("^(?:\\+|00)?\\d{7,15}$")
    private val ASCII_LETTER_REGEX = Regex("[A-Za-z]")
    private val OPT_OUT_CUE_REGEX =
        Regex(
            pattern =
                "\\b(?:" +
                    "(?:reply|text|send)\\s+(?:stop|end|quit|cancel)|" +
                    "stop\\s+to\\s+(?:opt[\\s-]?out|unsubscribe)|" +
                    "to\\s+(?:opt[\\s-]?out|unsubscribe)|" +
                    "opt[\\s-]?out|" +
                    "unsubscribe" +
                    ")\\b",
            option = RegexOption.IGNORE_CASE,
        )

    fun classifySenderReplyCapability(rawSender: String): PromoSenderReplyCapability {
        val trimmed = rawSender.trim()
        if (trimmed.isEmpty()) return PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE
        if (ASCII_LETTER_REGEX.containsMatchIn(trimmed)) {
            return PromoSenderReplyCapability.ONE_WAY_ALPHANUMERIC
        }
        val compact = trimmed.replace(PHONE_STRIP_REGEX, "")
        return when {
            SHORT_CODE_REGEX.matches(compact) -> PromoSenderReplyCapability.REPLY_CAPABLE_SHORT_CODE
            NUMERIC_PHONE_REGEX.matches(compact) -> PromoSenderReplyCapability.REPLY_CAPABLE_NUMERIC
            else -> PromoSenderReplyCapability.UNKNOWN_NON_REPLYABLE
        }
    }

    fun containsOptOutCue(messageBody: String): Boolean {
        if (messageBody.isBlank()) return false
        return OPT_OUT_CUE_REGEX.containsMatchIn(messageBody)
    }

    fun normalizeSenderKey(rawSender: String): String {
        val trimmed = rawSender.trim()
        if (trimmed.isEmpty()) return ""
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        val candidate = normalized.ifEmpty { trimmed.uppercase(Locale.ROOT) }
        return TraiDltHeaderParser.extractPrincipalEntityCode(candidate) ?: candidate
    }
}
