package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import java.util.Locale

internal const val MAX_CONTEXTUAL_SMART_REPLIES = 3

/**
 * Offline, deterministic contextual smart-reply generator for personal 1:1 and group threads.
 *
 * Suggestions are strictly suppressed for OTP messages, promotional/transactional/spam messages,
 * TRAI commercial sender headers, scam/phishing messages, and threads where the most recent
 * message was sent by the user.
 */
internal object ContextualSmartReplyEngine {
    private val otpExtractor = DeterministicOtpExtractor()
    private val scamDetector = DeterministicScamDetector()

    private val etaKeywords =
        listOf(
            "on your way",
            "on the way",
            "where are you",
            "how far",
            "reaching",
            "eta",
            "arrive",
            "arriving",
            "almost here",
            "coming?",
        )

    private val thanksKeywords =
        listOf(
            "thank you",
            "thanks",
            "thx",
            "ty!",
            "appreciate it",
            "much appreciated",
        )

    private val apologyKeywords =
        listOf(
            "sorry",
            "apologies",
            "my bad",
            "excuse me",
            "forgive me",
        )

    private val scheduleKeywords =
        listOf(
            "meet",
            "dinner",
            "lunch",
            "coffee",
            "tomorrow",
            "tonight",
            "weekend",
            "call me",
            "free to",
            "are you free",
            "what time",
            "schedule",
        )

    private val greetingKeywords =
        listOf(
            "good morning",
            "good evening",
            "good afternoon",
            "how are you",
            "how's it going",
            "what's up",
            "whats up",
        )

    private val shortGreetings = setOf("hi", "hey", "hello", "hiya", "yo", "sup")

    private val questionPrefixes =
        listOf(
            "can you",
            "could you",
            "did you",
            "are you",
            "will you",
            "do you",
            "have you",
            "would you",
            "should we",
            "want to",
            "wanna",
        )

    private val ackKeywords =
        listOf(
            "got it",
            "sounds good",
            "done",
            "sent",
            "shared",
            "reached",
            "landed",
            "home safe",
        )

    fun isEligibleForSmartReplies(
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
    ): Boolean {
        val lastMessage = messages.lastOrNull() ?: return false
        if (lastMessage.sms.messageId in outboundMetaByMessageId) return false
        val body = lastMessage.sms.body.trim()
        if (body.isEmpty()) return false
        if (lastMessage.decision.phishingBanner != null) return false
        if (MessageLabel.OTP in lastMessage.decision.labels) return false
        if (lastMessage.decision.category in SUPPRESSED_CATEGORIES) return false

        val header = TraiHeaderParser.parse(lastMessage.sms.sender)
        if (header.suffix != TraiSuffix.NONE) return false

        if (otpExtractor.extract(body) != null) return false
        val scamResult =
            scamDetector.evaluate(
                ScamEvaluationInput(
                    sender = lastMessage.sms.sender,
                    body = body,
                ),
            )
        if (scamResult.isSuspicious) return false

        return true
    }

    fun suggestReplies(body: String): List<String> {
        val normalized = body.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return emptyList()
        val stripped = normalized.trimEnd('!', '.', '?', ' ')

        return when {
            etaKeywords.any { normalized.contains(it) } ->
                listOf("On my way!", "Be there in 10 mins", "Running a few mins late")

            thanksKeywords.any { normalized.contains(it) } ->
                listOf("You're welcome!", "No problem!", "Anytime")

            apologyKeywords.any { normalized.contains(it) } ->
                listOf("No worries!", "All good", "Thanks for letting me know")

            scheduleKeywords.any { normalized.contains(it) } ->
                listOf("Sounds good!", "Let me check", "Can we do later?")

            stripped in shortGreetings || greetingKeywords.any { normalized.contains(it) } ->
                listOf("Hey! All good here", "Hi! How are you?", "Doing well, thanks!")

            normalized.endsWith("?") || questionPrefixes.any { normalized.startsWith(it) } ->
                listOf("Yes, sure!", "Sounds good", "I'll check and let you know")

            ackKeywords.any { normalized.contains(it) } ->
                listOf("Great, thanks!", "Awesome!", "Got it")

            else ->
                listOf("Sounds good", "Thanks!", "Got it")
        }.take(MAX_CONTEXTUAL_SMART_REPLIES)
    }

    fun resolveContextualSmartReplies(
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
        smartRepliesEnabled: Boolean = true,
        smartReplyProvider: ((List<EvaluatedSmsMessage>) -> List<String>)? = null,
    ): List<String> {
        if (!smartRepliesEnabled) return emptyList()
        if (!isEligibleForSmartReplies(messages, outboundMetaByMessageId)) return emptyList()
        val provided =
            smartReplyProvider
                ?.invoke(messages)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.take(MAX_CONTEXTUAL_SMART_REPLIES)
        if (!provided.isNullOrEmpty()) {
            return provided
        }
        val lastBody =
            messages
                .lastOrNull()
                ?.sms
                ?.body
                .orEmpty()
        return suggestReplies(lastBody)
    }

    private val SUPPRESSED_CATEGORIES =
        setOf(
            SmsCategory.PROMOTIONS,
            SmsCategory.TRANSACTIONS,
            SmsCategory.SPAM,
        )
}
