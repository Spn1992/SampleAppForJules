package com.mysmsapp.privatesms

import android.telephony.PhoneNumberUtils
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer

/**
 * Snapshot of `PROVIDER_BACKED` threads that contain at least one message starred in
 * [StarredMessageDao]. Used alongside thread-level [InboxThreadSummary.isStarred] so
 * `InboxFilterTab.STARRED` surfaces both starred conversations and conversations containing
 * individually starred messages.
 */
data class StarredMessageThreadIndex(
    val threadIds: Set<Long> = emptySet(),
    val fallbackAddresses: Set<String> = emptySet(),
) {
    fun matches(thread: InboxThreadSummary): Boolean {
        if (thread.threadId > 0L && thread.threadId in threadIds) {
            return true
        }
        val normalizedAddress = thread.senderAddress.trim().lowercase()
        return normalizedAddress.isNotEmpty() && normalizedAddress in fallbackAddresses
    }

    companion object {
        val Empty = StarredMessageThreadIndex()
    }
}

internal fun threadHasStarredContent(
    thread: InboxThreadSummary,
    starredMessageIndex: StarredMessageThreadIndex,
): Boolean = thread.isStarred || starredMessageIndex.matches(thread)

@Suppress("LongParameterList")
internal fun threadMatchesInboxFilter(
    thread: InboxThreadSummary,
    tab: InboxFilterTab,
    unreadOnly: Boolean,
    starredMessageIndex: StarredMessageThreadIndex = StarredMessageThreadIndex.Empty,
    draftsOnly: Boolean = false,
    failedOnly: Boolean = false,
): Boolean {
    val tabMatches =
        when (tab) {
            InboxFilterTab.STARRED -> !thread.isArchived && threadHasStarredContent(thread, starredMessageIndex)
            else -> thread.matchesFilter(tab)
        }
    return tabMatches &&
        (!unreadOnly || thread.isUnread) &&
        (!draftsOnly || thread.hasDraft) &&
        (!failedOnly || thread.hasFailedMessage)
}

internal fun parseCanonicalProviderMessageId(messageId: String): Pair<MessageProtocol, Long>? {
    val trimmed = messageId.trim()
    val (protocol, providerId) =
        when {
            trimmed.startsWith("sms:") -> MessageProtocol.SMS to trimmed.removePrefix("sms:").toLongOrNull()
            trimmed.startsWith("mms:") -> MessageProtocol.MMS to trimmed.removePrefix("mms:").toLongOrNull()
            else -> null to null
        }
    if (protocol == null || providerId == null || providerId <= 0L) {
        return null
    }
    return protocol to providerId
}

/**
 * Looks up an existing 1:1 thread ID for [participantAddress] without creating a new thread.
 * Excludes [excludeThreadId] (the active group MMS thread). The [cachedThreads] fast-path is
 * restricted to non-MMS (`!thread.isMms`) 1:1 SMS threads because group MMS summaries only store
 * the latest single `FROM` address; 1:1 MMS threads fall through to [boundedMessageQueryDao].
 */
internal suspend fun findExistingOneToOneThreadId(
    participantAddress: String,
    excludeThreadId: Long,
    cachedThreads: List<InboxThreadSummary>,
    boundedMessageQueryDao: BoundedMessageQueryDao,
): Long? =
    findExistingOneToOneThreadId(
        participantAddress = participantAddress,
        excludeThreadId = excludeThreadId,
        cachedThreads = cachedThreads,
        boundedMessageQueryDao = boundedMessageQueryDao,
        phoneNumberComparator = PhoneNumberUtils::compare,
    )

internal suspend fun findExistingOneToOneThreadId(
    participantAddress: String,
    excludeThreadId: Long,
    cachedThreads: List<InboxThreadSummary>,
    boundedMessageQueryDao: BoundedMessageQueryDao,
    phoneNumberComparator: (String, String) -> Boolean,
): Long? {
    val normalizedTarget = participantAddress.trim()
    if (normalizedTarget.isEmpty()) return null

    val targetKey = OneToOneTargetKey.from(normalizedTarget)
    val fromCachedThreads =
        cachedThreads
            .asSequence()
            .filter { !it.isMms && it.threadId > 0L && it.threadId != excludeThreadId }
            .firstOrNull { isSingleAddressMatch(it.senderAddress, targetKey, phoneNumberComparator) }
            ?.threadId
    if (fromCachedThreads != null) {
        return fromCachedThreads
    }

    return runCatching {
        boundedMessageQueryDao
            .getProviderBackedByAddress(normalizedTarget)
            .firstOrNull { meta -> meta.threadId > 0L && meta.threadId != excludeThreadId }
            ?.threadId
    }.getOrNull()
}

private const val TRAILING_DIGIT_PREFILTER_LENGTH = 7

private class OneToOneTargetKey private constructor(
    val trimmed: String,
    val normalized: String,
    val hasLettersOrAt: Boolean,
    val hasNonAsciiDigitOrDialableSymbol: Boolean,
    val trailingAsciiDigits: String,
) {
    fun shouldInvokePhoneComparator(candidate: String): Boolean {
        if (hasNonAsciiDigitOrDialableSymbol || trailingAsciiDigits.isEmpty()) {
            return true
        }
        var targetIndex = trailingAsciiDigits.length - 1
        var trailingDigitsMatch = true
        for (index in candidate.length - 1 downTo 0) {
            val ch = candidate[index]
            when {
                ch in '0'..'9' -> {
                    if (targetIndex >= 0) {
                        trailingDigitsMatch = trailingDigitsMatch && ch == trailingAsciiDigits[targetIndex]
                        targetIndex--
                    }
                }
                ch == '*' || ch == '#' || ch.isDigit() -> return true
            }
        }
        return trailingDigitsMatch && targetIndex < 0
    }

    companion object {
        fun from(trimmedTarget: String): OneToOneTargetKey {
            var hasLettersOrAt = false
            var hasNonAsciiDigitOrDialableSymbol = false
            val reversedDigits = CharArray(TRAILING_DIGIT_PREFILTER_LENGTH)
            var digitCount = 0

            for (index in trimmedTarget.length - 1 downTo 0) {
                val ch = trimmedTarget[index]
                when {
                    ch in '0'..'9' -> {
                        if (digitCount < TRAILING_DIGIT_PREFILTER_LENGTH) {
                            reversedDigits[digitCount] = ch
                            digitCount++
                        }
                    }
                    ch == '@' || ch.isLetter() -> hasLettersOrAt = true
                    ch == '*' || ch == '#' || ch.isDigit() -> hasNonAsciiDigitOrDialableSymbol = true
                }
            }

            val trailingDigits =
                if (digitCount == 0) {
                    ""
                } else {
                    CharArray(digitCount) { i -> reversedDigits[digitCount - 1 - i] }.concatToString()
                }

            return OneToOneTargetKey(
                trimmed = trimmedTarget,
                normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedTarget),
                hasLettersOrAt = hasLettersOrAt,
                hasNonAsciiDigitOrDialableSymbol = hasNonAsciiDigitOrDialableSymbol,
                trailingAsciiDigits = trailingDigits,
            )
        }
    }
}

private fun isSingleAddressMatch(
    candidateAddress: String,
    targetKey: OneToOneTargetKey,
    phoneNumberComparator: (String, String) -> Boolean = PhoneNumberUtils::compare,
): Boolean {
    val candidate = candidateAddress.trim()
    if (candidate.isEmpty() || candidate.contains(',') || candidate.contains(';')) {
        return false
    }
    if (candidate.equals(targetKey.trimmed, ignoreCase = true)) {
        return true
    }
    if (targetKey.hasLettersOrAt) {
        return targetKey.normalized.isNotEmpty() &&
            hasLettersOrAt(candidate) &&
            SenderAddressNormalizer.DEFAULT.normalize(candidate) == targetKey.normalized
    }
    return targetKey.shouldInvokePhoneComparator(candidate) &&
        phoneNumberComparator(candidate, targetKey.trimmed)
}

private fun hasLettersOrAt(value: String): Boolean {
    for (index in 0 until value.length) {
        val ch = value[index]
        if (ch == '@' || ch.isLetter()) {
            return true
        }
    }
    return false
}
