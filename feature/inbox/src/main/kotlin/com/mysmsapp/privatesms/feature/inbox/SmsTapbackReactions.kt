package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider

const val PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI = "pref_show_iphone_reactions_as_emoji"

val DEFAULT_QUICK_REACTION_EMOJIS: List<String> = listOf("👍", "❤️", "😂", "😮", "😢", "👎")

enum class TapbackAction {
    ADD,
    REMOVE,
}

sealed interface TapbackTarget {
    data class QuotedText(
        val text: String,
        val isTruncated: Boolean,
    ) : TapbackTarget

    data class AttachmentFallback(
        val phrase: String,
    ) : TapbackTarget
}

data class ParsedSmsTapback(
    val action: TapbackAction,
    val emoji: String,
    val target: TapbackTarget,
)

@Immutable
data class SmsReactionRecord(
    val emoji: String,
    val senderKey: String,
    val senderDisplayName: String,
    val isFromSelf: Boolean,
    val timestampEpochMs: Long,
    val sourceMessageId: String,
)

@Immutable
data class MessageReactionGroup(
    val emoji: String,
    val count: Int,
    val reactors: List<SmsReactionRecord>,
    val includesSelf: Boolean,
)

data class FoldedTapbackTimeline(
    val visibleMessages: List<EvaluatedSmsMessage>,
    val reactionsByMessageId: Map<String, List<MessageReactionGroup>>,
    val reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>>,
)

suspend fun setShowIphoneReactionsAsEmoji(
    appMetadataDao: AppMetadataDao?,
    enabled: Boolean,
    nowMillis: Long = System.currentTimeMillis(),
) {
    appMetadataDao?.upsertValue(
        key = PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI,
        value = enabled.toString(),
        nowMillis = nowMillis,
    )
}

fun parseShowIphoneReactionsPreference(raw: String?): Boolean {
    val normalized = raw?.trim()?.lowercase() ?: return true
    return when (normalized) {
        "false", "0", "off", "no" -> false
        else -> true
    }
}

/**
 * Deterministic, 100% offline parser for standard English iOS SMS tapback additions and removals.
 */
object SmsTapbackParser {
    private val STANDARD_ADD_PREFIXES: List<Pair<String, String>> =
        listOf(
            "Liked " to "👍",
            "Loved " to "❤️",
            "Disliked " to "👎",
            "Laughed at " to "😂",
            "Emphasized " to "‼️",
            "Questioned " to "❓",
        )

    private val STANDARD_REMOVE_PREFIXES: List<Pair<String, String>> =
        listOf(
            "Removed a like from " to "👍",
            "Removed a heart from " to "❤️",
            "Removed a love from " to "❤️",
            "Removed a dislike from " to "👎",
            "Removed a laugh from " to "😂",
            "Removed an emphasis from " to "‼️",
            "Removed an exclamation from " to "‼️",
            "Removed a question from " to "❓",
            "Removed a question mark from " to "❓",
        )

    private val REACTED_CUSTOM_REGEX =
        Regex("^Reacted\\s+(.+?)\\s+to\\s+(.+)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private val REMOVED_CUSTOM_REGEX =
        Regex("^Removed\\s+(.+?)\\s+from\\s+(.+)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private val ATTACHMENT_PHRASES: Set<String> =
        setOf(
            "an image",
            "a photo",
            "a video",
            "a movie",
            "an audio message",
            "a contact",
            "a file",
            "an attachment",
            "a location",
            "a sticker",
        )

    private val OPEN_QUOTES = charArrayOf('"', '\u201C', '\u201D', '\u00AB')
    private val CLOSE_QUOTES = charArrayOf('"', '\u201D', '\u201C', '\u00BB')

    fun parse(rawBody: String): ParsedSmsTapback? {
        val firstChar = firstNonWhitespaceChar(rawBody) ?: return null
        val isRemoveOrCustom = firstChar == 'R' || firstChar == 'r'
        if (!isRemoveOrCustom && !isStandardAddFirstChar(firstChar)) return null
        val body = rawBody.trim()
        if (body.length < 6) return null
        return if (isRemoveOrCustom) {
            parseRemoveOrCustom(body)
        } else {
            parseStandardAdd(body)
        }
    }

    private fun firstNonWhitespaceChar(text: String): Char? {
        for (i in text.indices) {
            val ch = text[i]
            if (!ch.isWhitespace()) return ch
        }
        return null
    }

    private fun isStandardAddFirstChar(ch: Char): Boolean =
        when (ch) {
            'L', 'l', 'D', 'd', 'E', 'e', 'Q', 'q' -> true
            else -> false
        }

    private fun parseStandardAdd(body: String): ParsedSmsTapback? {
        for ((prefix, emoji) in STANDARD_ADD_PREFIXES) {
            if (body.startsWith(prefix, ignoreCase = true)) {
                val remainder = body.substring(prefix.length).trim()
                val target = parseTarget(remainder) ?: return null
                return ParsedSmsTapback(TapbackAction.ADD, emoji, target)
            }
        }
        return null
    }

    private fun parseRemoveOrCustom(body: String): ParsedSmsTapback? {
        for ((prefix, emoji) in STANDARD_REMOVE_PREFIXES) {
            if (body.startsWith(prefix, ignoreCase = true)) {
                val remainder = body.substring(prefix.length).trim()
                val target = parseTarget(remainder) ?: return null
                return ParsedSmsTapback(TapbackAction.REMOVE, emoji, target)
            }
        }

        REACTED_CUSTOM_REGEX.matchEntire(body)?.let { match ->
            val emojiCandidate = match.groupValues[1].trim()
            val remainder = match.groupValues[2].trim()
            if (isValidReactionEmoji(emojiCandidate)) {
                val target = parseTarget(remainder) ?: return null
                return ParsedSmsTapback(TapbackAction.ADD, emojiCandidate, target)
            }
        }

        REMOVED_CUSTOM_REGEX.matchEntire(body)?.let { match ->
            val emojiCandidate = match.groupValues[1].trim()
            val remainder = match.groupValues[2].trim()
            if (isValidReactionEmoji(emojiCandidate)) {
                val target = parseTarget(remainder) ?: return null
                return ParsedSmsTapback(TapbackAction.REMOVE, emojiCandidate, target)
            }
        }

        return null
    }

    private fun parseTarget(remainder: String): TapbackTarget? {
        if (remainder.isEmpty()) return null

        val lowerNoPunct = remainder.trimEnd('.', '!').lowercase()
        if (lowerNoPunct in ATTACHMENT_PHRASES) {
            return TapbackTarget.AttachmentFallback(lowerNoPunct)
        }

        val firstChar = remainder.first()
        val lastChar = remainder.last()
        if (firstChar in OPEN_QUOTES && lastChar in CLOSE_QUOTES && remainder.length >= 2) {
            val inner = remainder.substring(1, remainder.length - 1)
            if (inner.isBlank()) return null
            val isTruncated = inner.endsWith("\u2026") || inner.endsWith("...")
            val cleanText =
                when {
                    inner.endsWith("\u2026") -> inner.dropLast(1).trimEnd()
                    inner.endsWith("...") -> inner.dropLast(3).trimEnd()
                    else -> inner
                }
            if (cleanText.isBlank()) return null
            return TapbackTarget.QuotedText(text = cleanText, isTruncated = isTruncated)
        }

        return null
    }

    private fun isValidReactionEmoji(candidate: String): Boolean {
        if (candidate.isEmpty() || candidate.length > 16) return false
        if (candidate.any { it.isWhitespace() }) return false
        // Reject plain ASCII words/digits so prose like "Removed something from ..." is never misparsed.
        if (candidate.all { it.code < 128 }) return false
        if (candidate.any { it in 'a'..'z' || it in 'A'..'Z' }) return false
        return true
    }
}

/**
 * Non-destructively folds parsed iOS tapback messages onto the nearest earlier matching target
 * bubble in the presentation layer. Never mutates or deletes stored SMS rows; unmatched or
 * ambiguous reaction messages stay visible as normal bubbles.
 */
fun foldSmsTapbackReactions(
    messages: List<EvaluatedSmsMessage>,
    outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
    mmsMetaByMessageId: Map<String, MmsMessageMeta> = emptyMap(),
    senderDisplayNamesByAddress: Map<String, String> = emptyMap(),
    enabled: Boolean = true,
): FoldedTapbackTimeline {
    if (!enabled || messages.isEmpty()) {
        return FoldedTapbackTimeline(
            visibleMessages = messages,
            reactionsByMessageId = emptyMap(),
            reactionRecordsByMessageId = emptyMap(),
        )
    }
    return TapbackTimelineFolder.fold(
        messages = messages,
        outboundMetaByMessageId = outboundMetaByMessageId,
        mmsMetaByMessageId = mmsMetaByMessageId,
        senderDisplayNamesByAddress = senderDisplayNamesByAddress,
    )
}

private object TapbackTimelineFolder {
    private const val SELF_REACTOR_KEY = "__self__"
    private const val MIN_TRUNCATED_PREFIX_FOR_MULTI_MATCH = 4

    fun fold(
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
        mmsMetaByMessageId: Map<String, MmsMessageMeta>,
        senderDisplayNamesByAddress: Map<String, String>,
    ): FoldedTapbackTimeline {
        val visibleMessages = ArrayList<EvaluatedSmsMessage>(messages.size)
        val visibleNormalizedBodies = ArrayList<String>(messages.size)
        val latestByNormalizedBody = HashMap<String, EvaluatedSmsMessage>()
        var truncatedPrefixIndex: TruncatedPrefixIndex? = null
        var latestAttachmentMessage: EvaluatedSmsMessage? = null
        val activeReactionsByTarget =
            LinkedHashMap<String, LinkedHashMap<Pair<String, String>, SmsReactionRecord>>()

        for (message in messages) {
            val parsed = SmsTapbackParser.parse(message.sms.body)
            val target = parsed?.target
            if (target is TapbackTarget.QuotedText && target.isTruncated && truncatedPrefixIndex == null) {
                truncatedPrefixIndex =
                    TruncatedPrefixIndex(MIN_TRUNCATED_PREFIX_FOR_MULTI_MATCH).apply {
                        backfill(visibleNormalizedBodies)
                    }
            }
            val targetMessage =
                if (target != null) {
                    findTargetMessage(
                        visibleMessages = visibleMessages,
                        visibleNormalizedBodies = visibleNormalizedBodies,
                        latestByNormalizedBody = latestByNormalizedBody,
                        truncatedPrefixIndex = truncatedPrefixIndex,
                        latestAttachmentMessage = latestAttachmentMessage,
                        target = target,
                    )
                } else {
                    null
                }
            if (parsed == null || targetMessage == null) {
                val normalizedBody = normalizeQuoteForMatching(message.sms.body)
                val visibleIndex = visibleMessages.size
                visibleMessages += message
                visibleNormalizedBodies += normalizedBody
                if (normalizedBody.isNotEmpty()) {
                    latestByNormalizedBody[normalizedBody] = message
                    truncatedPrefixIndex?.add(visibleIndex, normalizedBody)
                }
                if (isAttachmentCandidate(message, mmsMetaByMessageId[message.sms.messageId])) {
                    latestAttachmentMessage = message
                }
                continue
            }
            applyTapback(
                activeReactionsByTarget = activeReactionsByTarget,
                targetMessageId = targetMessage.sms.messageId,
                message = message,
                parsed = parsed,
                isOutbound = outboundMetaByMessageId.containsKey(message.sms.messageId),
                senderDisplayNamesByAddress = senderDisplayNamesByAddress,
            )
        }
        return buildTimeline(visibleMessages, activeReactionsByTarget)
    }

    @Suppress("LongParameterList")
    private fun applyTapback(
        activeReactionsByTarget: LinkedHashMap<String, LinkedHashMap<Pair<String, String>, SmsReactionRecord>>,
        targetMessageId: String,
        message: EvaluatedSmsMessage,
        parsed: ParsedSmsTapback,
        isOutbound: Boolean,
        senderDisplayNamesByAddress: Map<String, String>,
    ) {
        val rawSender = message.sms.sender.trim()
        val normalizedSenderKey =
            if (isOutbound) {
                SELF_REACTOR_KEY
            } else {
                ActiveSimProvider.normalizePhoneKey(rawSender).ifEmpty { rawSender.lowercase() }
            }
        val displayName =
            if (isOutbound) {
                "You"
            } else {
                senderDisplayNamesByAddress[rawSender]
                    ?: senderDisplayNamesByAddress[normalizedSenderKey]
                    ?: rawSender.ifEmpty { "Unknown" }
            }
        val targetMap = activeReactionsByTarget.getOrPut(targetMessageId) { LinkedHashMap() }
        val reactionKey = normalizedSenderKey to parsed.emoji
        when (parsed.action) {
            TapbackAction.ADD ->
                targetMap[reactionKey] =
                    SmsReactionRecord(
                        emoji = parsed.emoji,
                        senderKey = normalizedSenderKey,
                        senderDisplayName = displayName,
                        isFromSelf = isOutbound,
                        timestampEpochMs = message.sms.timestampEpochMs,
                        sourceMessageId = message.sms.messageId,
                    )
            TapbackAction.REMOVE -> targetMap.remove(reactionKey)
        }
    }

    private fun buildTimeline(
        visibleMessages: List<EvaluatedSmsMessage>,
        activeReactionsByTarget: Map<String, Map<Pair<String, String>, SmsReactionRecord>>,
    ): FoldedTapbackTimeline {
        val groupedByMessageId = LinkedHashMap<String, List<MessageReactionGroup>>()
        val recordsByMessageId = LinkedHashMap<String, List<SmsReactionRecord>>()
        for ((targetId, senderEmojiMap) in activeReactionsByTarget) {
            if (senderEmojiMap.isEmpty()) continue
            val allRecords = senderEmojiMap.values.toList()
            recordsByMessageId[targetId] = allRecords
            val grouped =
                allRecords
                    .groupBy { it.emoji }
                    .map { (emoji, reactors) ->
                        MessageReactionGroup(
                            emoji = emoji,
                            count = reactors.size,
                            reactors = reactors,
                            includesSelf = reactors.any { it.isFromSelf },
                        )
                    }
            if (grouped.isNotEmpty()) {
                groupedByMessageId[targetId] = grouped
            }
        }
        return FoldedTapbackTimeline(
            visibleMessages = visibleMessages,
            reactionsByMessageId = groupedByMessageId,
            reactionRecordsByMessageId = recordsByMessageId,
        )
    }

    private fun normalizeQuoteForMatching(text: String): String {
        var start = 0
        var end = text.lastIndex
        while (start <= end && text[start].isWhitespace()) start++
        while (end >= start && text[end].isWhitespace()) end--
        if (start > end) return ""

        val sb = StringBuilder(end - start + 1)
        var inWhitespace = false
        for (i in start..end) {
            val ch = text[i]
            if (isRegexWhitespace(ch)) {
                if (!inWhitespace) {
                    sb.append(' ')
                    inWhitespace = true
                }
            } else {
                inWhitespace = false
                sb.append(normalizeQuoteChar(ch))
            }
        }
        return sb.toString()
    }

    private fun isRegexWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000B' || ch == '\u000C'

    private fun normalizeQuoteChar(ch: Char): Char =
        when (ch) {
            '\u201C', '\u201D' -> '"'
            '\u2018', '\u2019' -> '\''
            else -> ch
        }

    private fun isAttachmentCandidate(
        message: EvaluatedSmsMessage,
        mmsMeta: MmsMessageMeta?,
    ): Boolean {
        if (mmsMeta != null && mmsMeta.parts.isNotEmpty()) return true
        return message.sms.body.isBlank() && mmsMeta != null
    }

    @Suppress("LongParameterList")
    private fun findTargetMessage(
        visibleMessages: List<EvaluatedSmsMessage>,
        visibleNormalizedBodies: List<String>,
        latestByNormalizedBody: Map<String, EvaluatedSmsMessage>,
        truncatedPrefixIndex: TruncatedPrefixIndex?,
        latestAttachmentMessage: EvaluatedSmsMessage?,
        target: TapbackTarget,
    ): EvaluatedSmsMessage? {
        if (visibleMessages.isEmpty()) return null
        return when (target) {
            is TapbackTarget.AttachmentFallback -> latestAttachmentMessage
            is TapbackTarget.QuotedText -> {
                val normalizedTarget = normalizeQuoteForMatching(target.text)
                if (normalizedTarget.isEmpty()) {
                    null
                } else if (!target.isTruncated) {
                    latestByNormalizedBody[normalizedTarget]
                } else {
                    findTruncatedQuotedTarget(
                        visibleMessages = visibleMessages,
                        visibleNormalizedBodies = visibleNormalizedBodies,
                        truncatedPrefixIndex = truncatedPrefixIndex,
                        normalizedTarget = normalizedTarget,
                    )
                }
            }
        }
    }

    private fun findTruncatedQuotedTarget(
        visibleMessages: List<EvaluatedSmsMessage>,
        visibleNormalizedBodies: List<String>,
        truncatedPrefixIndex: TruncatedPrefixIndex?,
        normalizedTarget: String,
    ): EvaluatedSmsMessage? {
        val requireSingleDistinctBody = normalizedTarget.length < MIN_TRUNCATED_PREFIX_FOR_MULTI_MATCH
        val candidateIndices = truncatedPrefixIndex?.candidatesFor(normalizedTarget) ?: return null
        var latestMatch: EvaluatedSmsMessage? = null
        var matchedBody: String? = null
        for (i in candidateIndices.lastIndex downTo 0) {
            val index = candidateIndices[i]
            val candidateBody = visibleNormalizedBodies[index]
            if (!candidateBody.startsWith(normalizedTarget, ignoreCase = false)) {
                continue
            }
            if (!requireSingleDistinctBody) {
                return visibleMessages[index]
            }
            if (latestMatch == null) {
                latestMatch = visibleMessages[index]
                matchedBody = candidateBody
            } else if (candidateBody != matchedBody) {
                return null
            }
        }
        return latestMatch
    }
}

private class TruncatedPrefixIndex(
    private val prefixLength: Int,
) {
    private val indicesByPrefix = HashMap<String, MutableList<Int>>()
    private val indicesByFirstChar = HashMap<Char, MutableList<Int>>()

    fun backfill(normalizedBodies: List<String>) {
        for (index in normalizedBodies.indices) {
            add(index, normalizedBodies[index])
        }
    }

    fun add(
        index: Int,
        normalizedBody: String,
    ) {
        if (normalizedBody.isEmpty()) return
        indicesByFirstChar.getOrPut(normalizedBody[0]) { ArrayList() }.add(index)
        if (normalizedBody.length >= prefixLength) {
            val prefix = normalizedBody.substring(0, prefixLength)
            indicesByPrefix.getOrPut(prefix) { ArrayList() }.add(index)
        }
    }

    fun candidatesFor(normalizedTarget: String): List<Int>? =
        if (normalizedTarget.length >= prefixLength) {
            indicesByPrefix[normalizedTarget.substring(0, prefixLength)]
        } else {
            indicesByFirstChar[normalizedTarget[0]]
        }
}

/**
 * Normalizes known equivalent tapback emoji representations so active-reaction comparisons match
 * consistently with [SmsTapbackParser].
 */
fun normalizeReactionEmoji(emoji: String): String =
    when (val trimmed = emoji.trim()) {
        "❤" -> "❤️"
        "!!" -> "‼️"
        else -> trimmed
    }

private object TapbackTargetFormatter {
    private const val MAX_QUOTE_LENGTH = 120

    fun format(
        targetBody: String,
        hasAttachment: Boolean,
    ): String {
        val cleanedBody = targetBody.trim()
        if (cleanedBody.isEmpty()) {
            return if (hasAttachment) "an image" else "a message"
        }
        val quoted =
            if (cleanedBody.length > MAX_QUOTE_LENGTH) {
                cleanedBody.take(MAX_QUOTE_LENGTH).trimEnd() + "\u2026"
            } else {
                cleanedBody
            }
        return "\u201C$quoted\u201D"
    }
}

/**
 * Formats a standard English iOS-compatible SMS fallback reaction message for sending via SMS.
 */
fun formatFallbackReactionSms(
    emoji: String,
    targetBody: String,
    hasAttachment: Boolean = false,
): String {
    val normalized = normalizeReactionEmoji(emoji)
    val verb =
        when (normalized) {
            "👍" -> "Liked"
            "❤️" -> "Loved"
            "👎" -> "Disliked"
            "😂" -> "Laughed at"
            "‼️" -> "Emphasized"
            "❓" -> "Questioned"
            else -> "Reacted $normalized to"
        }
    val target = TapbackTargetFormatter.format(targetBody = targetBody, hasAttachment = hasAttachment)
    return "$verb $target"
}

/**
 * Formats a standard English iOS-compatible SMS fallback reaction removal message for sending via SMS.
 */
fun formatFallbackReactionRemovalSms(
    emoji: String,
    targetBody: String,
    hasAttachment: Boolean = false,
): String {
    val normalized = normalizeReactionEmoji(emoji)
    val prefix =
        when (normalized) {
            "👍" -> "Removed a like from"
            "❤️" -> "Removed a heart from"
            "👎" -> "Removed a dislike from"
            "😂" -> "Removed a laugh from"
            "‼️" -> "Removed an emphasis from"
            "❓" -> "Removed a question from"
            else -> "Removed $normalized from"
        }
    val target = TapbackTargetFormatter.format(targetBody = targetBody, hasAttachment = hasAttachment)
    return "$prefix $target"
}

@Composable
internal fun MessageReactionChipsRow(
    messageId: String,
    reactions: List<MessageReactionGroup>,
    alignEnd: Boolean,
    onReactionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (reactions.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.testTag("message_reactions_row_$messageId"),
        ) {
            reactions.forEach { group ->
                val chipDescription =
                    pluralStringResource(
                        R.plurals.inbox_reaction_chip_cd,
                        group.count,
                        group.emoji,
                        group.count,
                    )
                val containerColor =
                    if (group.includesSelf) colors.primaryContainer else colors.surfaceContainerHigh
                val contentColor =
                    if (group.includesSelf) colors.onPrimaryContainer else colors.onSurface
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = chipDescription
                            }.clickable(
                                role = Role.Button,
                                onClick = onReactionClick,
                            ).testTag("reaction_chip_${messageId}_${group.emoji}"),
                ) {
                    Surface(
                        color = containerColor,
                        shape = CircleShape,
                        border =
                            BorderStroke(
                                width = 1.dp,
                                color = if (group.includesSelf) colors.primary else extended.controlBorder,
                            ),
                        modifier = Modifier.sizeIn(minWidth = 36.dp, minHeight = 28.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = group.emoji,
                                fontSize = 14.sp,
                            )
                            if (group.count > 1) {
                                Text(
                                    text = group.count.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = contentColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuickReactionBar(
    onSelectEmoji: (String) -> Unit,
    emojis: List<String> = DEFAULT_QUICK_REACTION_EMOJIS,
    selectedSelfEmojis: Set<String> = emptySet(),
    onOpenCustomEmojiPicker: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val normalizedSelected =
        remember(selectedSelfEmojis) {
            selectedSelfEmojis.mapTo(HashSet()) { normalizeReactionEmoji(it) }
        }
    val horizontalPadding = if (onOpenCustomEmojiPicker != null) 8.dp else 16.dp
    FlowRow(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding)
                .testTag("message_actions_quick_reaction_bar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        emojis.forEach { emoji ->
            val isSelected = normalizeReactionEmoji(emoji) in normalizedSelected
            val reactionCd =
                if (isSelected) {
                    stringResource(R.string.inbox_reaction_quick_remove_button_cd, emoji)
                } else {
                    stringResource(R.string.inbox_reaction_quick_button_cd, emoji)
                }
            Surface(
                color = if (isSelected) colors.primaryContainer else colors.surfaceContainerHigh,
                shape = CircleShape,
                border =
                    BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) colors.primary else extended.controlBorder,
                    ),
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics {
                            contentDescription = reactionCd
                            selected = isSelected
                        }.clickable(
                            role = Role.Button,
                            onClick = { onSelectEmoji(emoji) },
                        ).testTag("quick_reaction_emoji_$emoji"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = emoji,
                        fontSize = 20.sp,
                    )
                }
            }
        }
        if (onOpenCustomEmojiPicker != null) {
            val moreReactionsCd = stringResource(R.string.inbox_reaction_more_emojis_cd)
            Surface(
                color = colors.surfaceContainerHigh,
                shape = CircleShape,
                border = BorderStroke(1.dp, extended.controlBorder),
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = moreReactionsCd }
                        .clickable(
                            role = Role.Button,
                            onClick = onOpenCustomEmojiPicker,
                        ).testTag("quick_reaction_more_emojis_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun MessageReactionsDetailBottomSheetContent(
    reactions: List<SmsReactionRecord>,
    onRemoveSelfReaction: ((SmsReactionRecord) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dividerColor = LocalPrivateSmsExtendedColors.current.cardBorder
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_reactions_sheet_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("message_reactions_sheet_title"),
        )
        Text(
            text =
                if (reactions.isEmpty()) {
                    stringResource(R.string.inbox_reactions_empty)
                } else {
                    pluralStringResource(
                        R.plurals.inbox_reactions_sheet_subtitle,
                        reactions.size,
                        reactions.size,
                    )
                },
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier =
                Modifier
                    .padding(top = 2.dp, bottom = 12.dp)
                    .testTag("message_reactions_sheet_subtitle"),
        )

        reactions.forEachIndexed { index, record ->
            if (index > 0) {
                HorizontalDivider(thickness = 1.dp, color = dividerColor)
            }
            ReactionDetailRow(
                index = index,
                record = record,
                onRemoveSelfReaction = onRemoveSelfReaction,
            )
        }
    }
}

@Composable
private fun ReactionDetailRow(
    index: Int,
    record: SmsReactionRecord,
    onRemoveSelfReaction: ((SmsReactionRecord) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val reactorName =
        if (record.isFromSelf) {
            stringResource(R.string.inbox_reactions_you)
        } else {
            record.senderDisplayName
        }
    val timestampText =
        if (record.timestampEpochMs > 0L) {
            SmsDateFormatter.formatDayMonth(record.timestampEpochMs)
        } else {
            ""
        }
    val canRemove = record.isFromSelf && onRemoveSelfReaction != null
    val removeCd =
        if (canRemove) {
            stringResource(R.string.inbox_reactions_remove_row_cd, record.emoji)
        } else {
            null
        }
    val rowModifier =
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .let { base ->
                if (canRemove && removeCd != null) {
                    base
                        .semantics(mergeDescendants = true) {
                            contentDescription = removeCd
                        }.clickable(
                            role = Role.Button,
                            onClick = { onRemoveSelfReaction(record) },
                        )
                } else {
                    base
                }
            }.padding(vertical = 8.dp)
            .testTag("reaction_detail_row_$index")

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = record.emoji,
            fontSize = 22.sp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = reactorName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            if (canRemove) {
                Text(
                    text = stringResource(R.string.inbox_reactions_tap_to_remove),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                    modifier = Modifier.testTag("reaction_detail_tap_to_remove_$index"),
                )
            } else if (timestampText.isNotBlank()) {
                Text(
                    text = timestampText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        if (canRemove && timestampText.isNotBlank()) {
            Text(
                text = timestampText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
