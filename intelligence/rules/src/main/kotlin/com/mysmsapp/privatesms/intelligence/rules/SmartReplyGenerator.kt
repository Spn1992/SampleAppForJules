package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Input context for deterministic on-device smart-reply generation.
 *
 * Raw [body] is evaluated strictly in-memory and must never be logged or persisted.
 */
data class SmartReplyContext(
    val body: String,
    val sender: String = "",
    val category: SmsCategory? = null,
    val isScamFlagged: Boolean = false,
    val isOtp: Boolean = false,
    val maxSuggestions: Int = MAX_SUGGESTIONS,
) {
    companion object {
        const val MAX_SUGGESTIONS: Int = 3
    }
}

/**
 * 100% offline, deterministic smart-reply generator for incoming personal SMS messages.
 */
interface SmartReplyGenerator {
    fun generateReplies(context: SmartReplyContext): List<String>

    fun generateReplies(
        body: String,
        sender: String = "",
        category: SmsCategory? = null,
        isScamFlagged: Boolean = false,
        maxSuggestions: Int = SmartReplyContext.MAX_SUGGESTIONS,
    ): List<String> =
        generateReplies(
            SmartReplyContext(
                body = body,
                sender = sender,
                category = category,
                isScamFlagged = isScamFlagged,
                maxSuggestions = maxSuggestions,
            ),
        )
}

/**
 * Pure-Kotlin, zero-network, deterministic on-device smart-reply engine.
 *
 * Evaluates pre-compiled intent rules in sub-millisecond time while strictly suppressing
 * suggestions for OTPs, transactional/promotional alerts, scam-flagged messages, non-personal
 * categories/headers, and blank, overly long, or code-like messages.
 */
@Singleton
class DeterministicSmartReplyEngine
    @Inject
    constructor() : SmartReplyGenerator {
        override fun generateReplies(context: SmartReplyContext): List<String> {
            val limit = context.maxSuggestions.coerceAtMost(SmartReplyContext.MAX_SUGGESTIONS)
            if (limit <= 0) return emptyList()
            if (isSuppressedMetadata(context)) return emptyList()

            val trimmed = context.body.trim()
            if (trimmed.length < MIN_BODY_LENGTH || trimmed.length > MAX_BODY_LENGTH) {
                return emptyList()
            }
            if (OtpCodeExtractor.isOtpMessage(trimmed)) return emptyList()

            val lower = trimmed.lowercase(Locale.ROOT)
            if (SmartReplyPatterns.isSuppressedBody(trimmed, lower)) return emptyList()

            val matched = SmartReplyPatterns.matchIntentReplies(lower)
            return if (matched.size <= limit) matched else matched.subList(0, limit)
        }

        private fun isSuppressedMetadata(context: SmartReplyContext): Boolean {
            if (context.isScamFlagged || context.isOtp) return true
            val category = context.category
            if (category != null && category != SmsCategory.PERSONAL) return true
            if (context.sender.isNotBlank() && isNonPersonalSender(context.sender)) return true
            return false
        }

        private fun isNonPersonalSender(sender: String): Boolean {
            val header = TraiHeaderParser.parse(sender)
            val isCommercialSuffix = header.suffix != TraiSuffix.NONE
            val isCommercialKind =
                header.senderKind == SenderKind.DLT_HEADER ||
                    header.senderKind == SenderKind.PROMO_NUMERIC_140 ||
                    header.senderKind == SenderKind.SERVICE_NUMERIC_160 ||
                    header.senderKind == SenderKind.SHORT_CODE
            return isCommercialSuffix || isCommercialKind
        }

        companion object {
            private const val MIN_BODY_LENGTH = 2
            private const val MAX_BODY_LENGTH = 320
        }
    }

private data class SmartReplyIntentRule(
    val pattern: Regex,
    val replies: List<String>,
)

private object SmartReplyPatterns {
    private val TRANSACTIONAL_PATTERN =
        Regex(
            """\b(?:debited|credited|a/c|acct|account\s+no|upi\s+ref|utr|avail(?:able)?\s+bal|""" +
                """statement\s+is\s+ready|bill\s+due|emi\s+due|invoice|policy\s+no|awb|""" +
                """tracking\s+(?:id|no|number)|order\s+#?\d|pnr|mandate|auto-?debit)\b""",
        )

    private val PROMOTIONAL_PATTERN =
        Regex(
            """\b(?:unsubscribe|reply\s+stop|flat\s+\d+%\s+off|use\s+code|promo\s+code|""" +
                """coupon\s+code|shop\s+now|limited\s+time\s+offer|pre-?approved\s+loan|""" +
                """t&c\s+apply|cashback\s+offer|mega\s+sale|exclusive\s+deal)\b""",
        )

    private val SCAM_LURE_PATTERN =
        Regex(
            """\b(?:kyc\s+(?:suspended|blocked|expired|pending)|account\s+(?:blocked|suspended|frozen)|""" +
                """electricity\s+(?:bill|power)\s+.*disconnect|update\s+(?:your\s+)?(?:kyc|pan)|""" +
                """click\s+(?:here|now)\s+to\s+verify|you\s+have\s+won\s+(?:a\s+)?(?:lottery|prize)|""" +
                """bit\.ly/|tinyurl\.com/|\.apk\b)\b""",
        )

    private val URL_ONLY_PATTERN = Regex("""^(?:https?://\S+|www\.\S+)$""")
    private val WORD_PATTERN = Regex("""[a-z]{2,}""")

    private val INTENT_RULES: List<SmartReplyIntentRule> =
        listOf(
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:call\s+me|give\s+me\s+a\s+call|can\s+you\s+call|could\s+you\s+call|""" +
                            """ring\s+me|call\s+back|callback|missed\s+call|please\s+call|pls\s+call)\b""",
                    ),
                replies = listOf("Calling you now", "Will call in a bit", "Can't talk right now"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:where\s+are\s+you|where\s+r\s+u|where\s+u\s+at|have\s+you\s+reached|""" +
                            """did\s+you\s+reach|are\s+you\s+here|u\s+there\?)\b""",
                    ),
                replies = listOf("On my way!", "Almost there", "Just reached"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:when\s+will\s+you|when\s+are\s+you|what\s+time|how\s+long|how\s+far|eta\??)\b""",
                    ),
                replies = listOf("About 10 mins", "On my way!", "Will let you know"),
            ),
            SmartReplyIntentRule(
                pattern = Regex("""\b(?:thank\s+you|thanks|thx|tysm|appreciate\s+it)\b"""),
                replies = listOf("You're welcome!", "No problem!", "Anytime"),
            ),
            SmartReplyIntentRule(
                pattern = Regex("""\b(?:sorry|my\s+bad|apologize|apologies|forgive\s+me|didn'?t\s+mean\s+to)\b"""),
                replies = listOf("No worries!", "It's totally fine", "All good"),
            ),
            SmartReplyIntentRule(
                pattern = Regex("""\b(?:good\s+morning|gm)\b"""),
                replies = listOf("Good morning!", "Morning! How are you?", "Hey, good morning"),
            ),
            SmartReplyIntentRule(
                pattern = Regex("""\b(?:good\s+night|gn|sweet\s+dreams)\b"""),
                replies = listOf("Good night!", "Sleep well!", "Night, talk tomorrow"),
            ),
            SmartReplyIntentRule(
                pattern = Regex("""\b(?:how\s+are\s+you|how\s+r\s+u|how'?s\s+it\s+going|what'?s\s+up|wassup)\b"""),
                replies = listOf("Doing great, you?", "All good! What about you?", "Busy, will text soon"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:free\s+(?:tonight|today|tomorrow|this\s+weekend)|dinner|lunch|coffee|""" +
                            """meet\s+up|hang\s+out|movie|are\s+you\s+coming|want\s+to\s+join|wanna\s+join)\b""",
                    ),
                replies = listOf("Sounds good!", "Count me in", "Let me check and get back"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:can\s+you\s+send|could\s+you\s+send|please\s+send|pls\s+send|""" +
                            """share\s+the|forward\s+me|can\s+you\s+check|could\s+you\s+check|let\s+me\s+know|lmk)\b""",
                    ),
                replies = listOf("Sure, sending now", "On it!", "Will do shortly"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """^(?:hi|hey|hello|heya|yo|good\s+afternoon|good\s+evening)[!.,\s]*$""",
                    ),
                replies = listOf("Hey!", "Hi! What's up?", "Hello!"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """(?:^(?:are\s+you|did\s+you|do\s+you|can\s+you|will\s+you|would\s+you|""" +
                            """have\s+you|is\s+it|should\s+i|should\s+we)\b|\?$)""",
                    ),
                replies = listOf("Yes", "No", "Let me check"),
            ),
            SmartReplyIntentRule(
                pattern =
                    Regex(
                        """\b(?:on\s+my\s+way|omw|be\s+there|see\s+you|cya|leaving\s+now|""" +
                            """reached|done|sent|got\s+it|sounds\s+good|okay|ok|cool|great|awesome)\b""",
                    ),
                replies = listOf("Sounds good!", "Got it, thanks", "See you soon"),
            ),
        )

    fun isSuppressedBody(
        trimmed: String,
        lower: String,
    ): Boolean {
        if (URL_ONLY_PATTERN.matches(lower)) return true
        if (isCodeLike(trimmed, lower)) return true
        return TRANSACTIONAL_PATTERN.containsMatchIn(lower) ||
            PROMOTIONAL_PATTERN.containsMatchIn(lower) ||
            SCAM_LURE_PATTERN.containsMatchIn(lower)
    }

    fun matchIntentReplies(lower: String): List<String> {
        for (rule in INTENT_RULES) {
            if (rule.pattern.containsMatchIn(lower)) {
                return rule.replies
            }
        }
        return emptyList()
    }

    private fun isCodeLike(
        trimmed: String,
        lower: String,
    ): Boolean {
        if (!WORD_PATTERN.containsMatchIn(lower)) return true
        var digits = 0
        var letters = 0
        var nonSpace = 0
        for (ch in trimmed) {
            if (ch.isWhitespace()) continue
            nonSpace++
            when {
                ch.isDigit() -> digits++
                ch.isLetter() -> letters++
            }
        }
        if (nonSpace == 0) return true
        if (digits >= MIN_CODE_DIGITS && digits * 2 >= nonSpace) return true
        val isSingleLongToken = !trimmed.any { it.isWhitespace() } && trimmed.length >= SINGLE_TOKEN_CODE_LENGTH
        val hasMixedCodeChars = digits > 0 && letters > 0
        return isSingleLongToken && hasMixedCodeChars
    }

    private const val MIN_CODE_DIGITS = 4
    private const val SINGLE_TOKEN_CODE_LENGTH = 8
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SmartReplyModule {
    @Binds
    @Singleton
    abstract fun bindSmartReplyGenerator(impl: DeterministicSmartReplyEngine): SmartReplyGenerator
}
