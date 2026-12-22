package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.Immutable
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.feature.compose.stripDuplicatedMmsSubjectFromBody
import java.util.Locale

/**
 * Represents the message currently targeted for a quoted reply in the conversation composer.
 */
@Immutable
data class QuotedReplyTarget(
    val messageId: String,
    val senderLabel: String,
    val previewText: String,
    val isOutbound: Boolean = false,
    val hasAttachment: Boolean = false,
)

/**
 * Statelessly parsed representation of an inline quoted SMS/MMS message body.
 */
@Immutable
data class ParsedInlineQuote(
    val quotedText: String,
    val replyBody: String,
)

/**
 * Pure formatting, parsing, and original-message lookup helpers for inline SMS/MMS quoted replies.
 */
object SmsInlineQuoteSupport {
    const val MAX_INLINE_QUOTE_LENGTH = 120
    private const val TRUNCATION_ELLIPSIS = "..."
    private const val UNICODE_ELLIPSIS = "\u2026"
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val QUOTE_LINE_REGEX = Regex("^>\\s*[\"\u201C](.+)[\"\u201D]\\s*$")

    fun buildQuotedReplyTarget(
        item: EvaluatedSmsMessage,
        senderLabel: String,
        hasAttachment: Boolean,
        attachmentFallbackLabel: String,
        emptyMessageFallbackLabel: String,
    ): QuotedReplyTarget {
        val rawBody = item.sms.body.trim()
        val unwrappedBody =
            parseInlineQuotedMessage(rawBody)
                ?.replyBody
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: rawBody
        val normalizedBody = normalizeInlineWhitespace(unwrappedBody)
        val previewText =
            when {
                normalizedBody.isNotEmpty() -> normalizedBody
                hasAttachment -> attachmentFallbackLabel
                else -> emptyMessageFallbackLabel
            }
        return QuotedReplyTarget(
            messageId = item.sms.messageId,
            senderLabel = senderLabel.ifBlank { item.sms.sender },
            previewText = previewText,
            isOutbound = false,
            hasAttachment = hasAttachment,
        )
    }

    fun formatInlineQuotePrefix(previewText: String): String {
        val cleaned = normalizeInlineWhitespace(previewText)
        if (cleaned.isEmpty()) return ""
        val bounded =
            if (cleaned.length > MAX_INLINE_QUOTE_LENGTH) {
                cleaned.take(MAX_INLINE_QUOTE_LENGTH).trimEnd() + TRUNCATION_ELLIPSIS
            } else {
                cleaned
            }
        return "> \"$bounded\""
    }

    fun composeOutboundReplyBody(
        draft: String,
        quotedReplyTarget: QuotedReplyTarget?,
        activeSignature: String?,
        simpleCharactersEnabled: Boolean,
        isMms: Boolean,
    ): String {
        val signedBody =
            SmsSignatureResolver.applySignatureToBody(
                body = draft,
                activeSignature = activeSignature,
            )
        val quotePrefix =
            quotedReplyTarget
                ?.previewText
                ?.let(::formatInlineQuotePrefix)
                ?.takeIf { it.isNotEmpty() }
        val combinedBody =
            when {
                quotePrefix == null -> signedBody
                signedBody.isBlank() -> quotePrefix
                else -> "$quotePrefix\n$signedBody"
            }
        return if (simpleCharactersEnabled && !isMms) {
            SmsSimpleCharacterTransliterator.transliterate(combinedBody)
        } else {
            combinedBody
        }
    }

    fun parseInlineQuotedMessage(body: String): ParsedInlineQuote? {
        if (!body.startsWith(">")) return null
        val newlineIndex = body.indexOf('\n')
        val firstLine =
            if (newlineIndex >= 0) {
                body.substring(0, newlineIndex).trimEnd('\r')
            } else {
                body.trimEnd('\r')
            }
        val match = QUOTE_LINE_REGEX.matchEntire(firstLine) ?: return null
        val quotedText = normalizeInlineWhitespace(match.groupValues[1])
        if (quotedText.isEmpty()) return null
        val replyBody =
            if (newlineIndex >= 0) {
                body.substring(newlineIndex + 1).trimStart('\r', '\n')
            } else {
                ""
            }
        return ParsedInlineQuote(
            quotedText = quotedText,
            replyBody = replyBody,
        )
    }

    fun resolveQuotedOriginalMessageIds(
        messages: List<EvaluatedSmsMessage>,
        mmsMetaByMessageId: Map<String, MmsMessageMeta>,
        attachmentFallbackLabels: Set<String> = emptySet(),
    ): Map<String, String> {
        if (messages.isEmpty()) return emptyMap()
        val parsedQuotes = arrayOfNulls<ParsedInlineQuote>(messages.size)
        var lastQuotedIndex = -1
        for (index in messages.indices) {
            val item = messages[index]
            val mmsSubject = mmsMetaByMessageId[item.sms.messageId]?.subject.orEmpty().trim()
            val displayBody = stripDuplicatedMmsSubjectFromBody(item.sms.body, mmsSubject.ifEmpty { null })
            val parsed = parseInlineQuotedMessage(displayBody)
            if (parsed != null) {
                parsedQuotes[index] = parsed
                lastQuotedIndex = index
            }
        }
        if (lastQuotedIndex < 0) return emptyMap()

        val normalizedAttachmentFallbacks =
            attachmentFallbackLabels.mapTo(HashSet(attachmentFallbackLabels.size)) { it.lowercase(Locale.ROOT) }
        val latestMatchIndexByKey = HashMap<String, Int>(lastQuotedIndex * 2)
        val priorCandidates = ArrayList<IndexedQuoteCandidate>(lastQuotedIndex)
        val resolvedByMessageId = HashMap<String, String>()
        var latestAttachmentOnlyIndex = -1

        for (index in 0..lastQuotedIndex) {
            val item = messages[index]
            val currentMessageId = item.sms.messageId
            parsedQuotes[index]?.let { parsedQuote ->
                val matchedIndex =
                    resolveIndexedQuoteMatch(
                        quotedText = parsedQuote.quotedText,
                        latestMatchIndexByKey = latestMatchIndexByKey,
                        priorCandidates = priorCandidates,
                        latestAttachmentOnlyIndex = latestAttachmentOnlyIndex,
                        normalizedAttachmentFallbacks = normalizedAttachmentFallbacks,
                    )
                if (matchedIndex >= 0) {
                    resolvedByMessageId[currentMessageId] = messages[matchedIndex].sms.messageId
                }
            }
            if (index == lastQuotedIndex) break
            val candidateBody = extractComparableCandidateBody(item.sms.body)
            if (candidateBody.isEmpty()) {
                if (!mmsMetaByMessageId[currentMessageId]?.parts.isNullOrEmpty()) {
                    latestAttachmentOnlyIndex = index
                }
            } else {
                val transliteratedBody = SmsSimpleCharacterTransliterator.transliterate(candidateBody)
                val normalizedLower = candidateBody.lowercase(Locale.ROOT)
                val transliteratedLower = transliteratedBody.lowercase(Locale.ROOT)
                latestMatchIndexByKey[normalizedLower] = index
                latestMatchIndexByKey[transliteratedLower] = index
                priorCandidates.add(IndexedQuoteCandidate(index, normalizedLower, transliteratedLower))
            }
        }
        return resolvedByMessageId
    }

    fun findQuotedOriginalMessageId(
        quotedText: String,
        currentMessageId: String,
        messages: List<EvaluatedSmsMessage>,
        mmsMetaByMessageId: Map<String, MmsMessageMeta>,
        attachmentFallbackLabels: Set<String> = emptySet(),
    ): String? {
        val normalizedQuote = normalizeInlineWhitespace(quotedText)
        if (normalizedQuote.isEmpty() || messages.isEmpty()) return null
        val currentIndex = messages.indexOfLast { it.sms.messageId == currentMessageId }
        val searchEndIndex = if (currentIndex > 0) currentIndex - 1 else messages.lastIndex
        val isTruncated =
            normalizedQuote.endsWith(TRUNCATION_ELLIPSIS) || normalizedQuote.endsWith(UNICODE_ELLIPSIS)
        val truncatedPrefix =
            when {
                normalizedQuote.endsWith(TRUNCATION_ELLIPSIS) ->
                    normalizedQuote.removeSuffix(TRUNCATION_ELLIPSIS).trimEnd()
                normalizedQuote.endsWith(UNICODE_ELLIPSIS) ->
                    normalizedQuote.removeSuffix(UNICODE_ELLIPSIS).trimEnd()
                else -> normalizedQuote
            }
        val matchQuery =
            QuoteMatchQuery(
                normalizedQuote = normalizedQuote,
                truncatedPrefix = truncatedPrefix,
                isTruncated = isTruncated,
                isAttachmentFallbackQuote =
                    attachmentFallbackLabels.any { it.equals(normalizedQuote, ignoreCase = true) },
            )

        for (index in searchEndIndex downTo 0) {
            val candidate = messages[index]
            if (candidate.sms.messageId == currentMessageId) continue
            val candidateBody = extractComparableCandidateBody(candidate.sms.body)
            val hasAttachment = !mmsMetaByMessageId[candidate.sms.messageId]?.parts.isNullOrEmpty()
            if (matchesQuotedCandidate(candidateBody, hasAttachment, matchQuery)) {
                return candidate.sms.messageId
            }
        }
        return null
    }

    private data class QuoteMatchQuery(
        val normalizedQuote: String,
        val truncatedPrefix: String,
        val isTruncated: Boolean,
        val isAttachmentFallbackQuote: Boolean,
    )

    private data class IndexedQuoteCandidate(
        val index: Int,
        val normalizedLower: String,
        val transliteratedLower: String,
    )

    private fun resolveIndexedQuoteMatch(
        quotedText: String,
        latestMatchIndexByKey: Map<String, Int>,
        priorCandidates: List<IndexedQuoteCandidate>,
        latestAttachmentOnlyIndex: Int,
        normalizedAttachmentFallbacks: Set<String>,
    ): Int {
        val normalizedQuoteKey = quotedText.lowercase(Locale.ROOT)
        val attachmentIndex =
            if (normalizedQuoteKey in normalizedAttachmentFallbacks) latestAttachmentOnlyIndex else -1
        var bestIndex = maxOf(attachmentIndex, latestMatchIndexByKey[normalizedQuoteKey] ?: -1)
        val truncatedPrefix =
            when {
                normalizedQuoteKey.endsWith(TRUNCATION_ELLIPSIS) ->
                    normalizedQuoteKey.removeSuffix(TRUNCATION_ELLIPSIS).trimEnd()
                normalizedQuoteKey.endsWith(UNICODE_ELLIPSIS) ->
                    normalizedQuoteKey.removeSuffix(UNICODE_ELLIPSIS).trimEnd()
                else -> ""
            }
        if (truncatedPrefix.isNotEmpty()) {
            for (candidateIdx in priorCandidates.lastIndex downTo 0) {
                val candidate = priorCandidates[candidateIdx]
                if (candidate.index <= bestIndex) break
                if (candidate.normalizedLower.startsWith(truncatedPrefix) ||
                    candidate.transliteratedLower.startsWith(truncatedPrefix)
                ) {
                    bestIndex = candidate.index
                    break
                }
            }
        }
        return bestIndex
    }

    private fun extractComparableCandidateBody(rawBody: String): String {
        val trimmed = rawBody.trim()
        val unwrapped =
            parseInlineQuotedMessage(trimmed)
                ?.replyBody
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: trimmed
        return normalizeInlineWhitespace(unwrapped)
    }

    private fun matchesQuotedCandidate(
        candidateBody: String,
        hasAttachment: Boolean,
        query: QuoteMatchQuery,
    ): Boolean {
        if (candidateBody.isEmpty()) {
            return query.isAttachmentFallbackQuote && hasAttachment
        }
        if (candidateBody.equals(query.normalizedQuote, ignoreCase = true)) {
            return true
        }
        val transliteratedCandidate = SmsSimpleCharacterTransliterator.transliterate(candidateBody)
        if (transliteratedCandidate.equals(query.normalizedQuote, ignoreCase = true)) {
            return true
        }
        if (query.isTruncated && query.truncatedPrefix.isNotEmpty()) {
            return candidateBody.startsWith(query.truncatedPrefix, ignoreCase = true) ||
                transliteratedCandidate.startsWith(query.truncatedPrefix, ignoreCase = true)
        }
        return false
    }

    private fun normalizeInlineWhitespace(text: String): String = text.trim().replace(WHITESPACE_REGEX, " ")
}
