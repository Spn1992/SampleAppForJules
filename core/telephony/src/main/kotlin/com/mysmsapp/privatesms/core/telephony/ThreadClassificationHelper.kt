package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.model.MessageCategory
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderSuffix
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlin.math.abs

data class ClassifiedThreadMetadata(
    val displayTitle: String,
    val category: MessageCategory,
    val traiHeaderSuffix: TraiHeaderSuffix,
    val labels: List<String>,
    val isOtp: Boolean,
)

/**
 * Deterministic on-device classifier for `thread_summaries` mapping Indian TRAI DLT sender headers,
 * personal numbers, and message snippets into [MessageCategory], [TraiHeaderSuffix], and Smart Inbox tags.
 */
object ThreadClassificationHelper {

    private val OTP_REGEX = Regex(
        "\\b(?:otp|one[-\\s]?time\\s+password|verification\\s+code|auth\\s+code)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val BANKING_REGEX = Regex(
        "\\b(?:upi|debit|debited|credit|credited|rs\\.?|inr|netbanking|a/c|acct|hdfc|sbi|icici|axis|bank)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TRAVEL_REGEX = Regex(
        "\\b(?:pnr|irctc|coach|berth|flight|boarding|indigo|train|ticket)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val PROMO_REGEX = Regex(
        "\\b(?:%\\s*off|flat\\s+rs|use\\s+code|sale|cashback\\s+offer|unsubscribe)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun classify(
        senderAddress: String,
        bodyOrSnippet: String,
        isMms: Boolean = false,
    ): ClassifiedThreadMetadata {
        val traiInfo = TraiHeaderParser.parse(senderAddress)
        val traiSuffix = when (traiInfo.suffix) {
            TraiSuffix.P -> TraiHeaderSuffix.PROMOTIONAL
            TraiSuffix.S -> TraiHeaderSuffix.SERVICE
            TraiSuffix.T -> TraiHeaderSuffix.TRANSACTIONAL
            TraiSuffix.G -> TraiHeaderSuffix.GOVERNMENT
            TraiSuffix.NONE -> TraiHeaderSuffix.UNCLASSIFIED
        }

        val isOtp = !isMms && OTP_REGEX.containsMatchIn(bodyOrSnippet)
        val isBanking = BANKING_REGEX.containsMatchIn(bodyOrSnippet) ||
            senderAddress.contains("BANK", ignoreCase = true) ||
            senderAddress.contains("HDFC", ignoreCase = true) ||
            senderAddress.contains("SBI", ignoreCase = true) ||
            senderAddress.contains("ICICI", ignoreCase = true)
        val isTravel = TRAVEL_REGEX.containsMatchIn(bodyOrSnippet) ||
            senderAddress.contains("IRCTC", ignoreCase = true)
        val isPromoText = PROMO_REGEX.containsMatchIn(bodyOrSnippet)

        val category = when {
            traiSuffix == TraiHeaderSuffix.PROMOTIONAL ||
                traiInfo.senderKind == SenderKind.PROMO_NUMERIC_140 -> MessageCategory.PROMOTIONS
            traiSuffix == TraiHeaderSuffix.TRANSACTIONAL ||
                traiSuffix == TraiHeaderSuffix.SERVICE ||
                traiSuffix == TraiHeaderSuffix.GOVERNMENT -> {
                if (isPromoText && !isOtp && !isBanking && !isTravel) {
                    MessageCategory.PROMOTIONS
                } else {
                    MessageCategory.TRANSACTIONS
                }
            }
            isOtp || isBanking || isTravel -> MessageCategory.TRANSACTIONS
            isPromoText -> MessageCategory.PROMOTIONS
            traiInfo.senderKind == SenderKind.PERSONAL_NUMBER || isMms ||
                senderAddress.any { it.isWhitespace() } -> MessageCategory.PERSONAL
            else -> MessageCategory.PERSONAL
        }

        val labels = buildList {
            if (isOtp) add("OTP")
            if (isBanking && !isOtp) add("Banking")
            if (isTravel) add("Travel")
            if (traiSuffix == TraiHeaderSuffix.GOVERNMENT && "Government" !in this) {
                // Suffix pill already displays "Government -G", keep secondary domain tag clean
            }
            if (category == MessageCategory.PROMOTIONS) add("Offer")
        }

        val displayTitle = when (traiInfo.senderKind) {
            SenderKind.DLT_HEADER -> traiInfo.normalizedSender
            else -> senderAddress.trim().ifEmpty { "Unknown" }
        }

        return ClassifiedThreadMetadata(
            displayTitle = displayTitle,
            category = category,
            traiHeaderSuffix = traiSuffix,
            labels = labels,
            isOtp = isOtp,
        )
    }

    fun fallbackThreadIdForSender(senderAddress: String): Long {
        val canonical = TraiHeaderParser.parse(senderAddress).normalizedSender
        return (abs(canonical.hashCode().toLong()) % 900_000_000L) + 100_000_000L
    }

    fun formatAttachmentSize(bytes: Long): String = when {
        bytes <= 0L -> "MMS"
        bytes >= 1_048_576L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1_024L -> "${(bytes + 512L) / 1_024L} KB"
        else -> "$bytes B"
    }
}
