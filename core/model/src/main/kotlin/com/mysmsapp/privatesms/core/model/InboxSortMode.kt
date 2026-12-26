package com.mysmsapp.privatesms.core.model

import java.util.Locale

/**
 * Conversation ordering modes supported by the inbox presentation pipeline.
 *
 * Across every mode, pinned threads remain anchored at the top ordered by
 * [InboxThreadSummary.pinnedAtMillis] descending (matching `BackgroundInboxSorter`).
 */
enum class InboxSortMode(
    val storageValue: String,
) {
    NEWEST_FIRST(storageValue = "newest_first"),
    OLDEST_FIRST(storageValue = "oldest_first"),
    UNREAD_FIRST(storageValue = "unread_first"),
    SENDER_A_Z(storageValue = "sender_a_z"),
    ;

    fun comparator(): Comparator<InboxThreadSummary> =
        when (this) {
            NEWEST_FIRST -> NEWEST_FIRST_COMPARATOR
            OLDEST_FIRST -> OLDEST_FIRST_COMPARATOR
            UNREAD_FIRST -> UNREAD_FIRST_COMPARATOR
            SENDER_A_Z -> SENDER_A_Z_COMPARATOR
        }

    companion object {
        val DEFAULT: InboxSortMode = NEWEST_FIRST

        fun fromStorageValue(raw: String?): InboxSortMode {
            if (raw.isNullOrBlank()) return DEFAULT
            val normalized = raw.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { mode ->
                mode.storageValue == normalized || mode.name.equals(normalized, ignoreCase = true)
            } ?: DEFAULT
        }

        private val NEWEST_FIRST_COMPARATOR: Comparator<InboxThreadSummary> =
            buildInboxComparator { a, b ->
                b.timestampEpochMs.compareTo(a.timestampEpochMs)
            }

        private val OLDEST_FIRST_COMPARATOR: Comparator<InboxThreadSummary> =
            buildInboxComparator { a, b ->
                a.timestampEpochMs.compareTo(b.timestampEpochMs)
            }

        private val UNREAD_FIRST_COMPARATOR: Comparator<InboxThreadSummary> =
            buildInboxComparator { a, b ->
                b.isUnread.compareTo(a.isUnread)
            }

        private val SENDER_A_Z_COMPARATOR: Comparator<InboxThreadSummary> =
            buildInboxComparator { a, b ->
                normalizedSenderSortKey(a).compareTo(normalizedSenderSortKey(b))
            }

        private fun buildInboxComparator(
            unpinnedPrimaryCompare: (InboxThreadSummary, InboxThreadSummary) -> Int,
        ): Comparator<InboxThreadSummary> =
            Comparator { a, b ->
                when {
                    a.isPinned != b.isPinned -> if (a.isPinned) -1 else 1
                    a.isPinned -> {
                        val pinnedOrder = b.pinnedAtMillis.compareTo(a.pinnedAtMillis)
                        if (pinnedOrder != 0) pinnedOrder else compareDeterministicTieBreakers(a, b)
                    }
                    else -> {
                        val primaryOrder = unpinnedPrimaryCompare(a, b)
                        if (primaryOrder != 0) primaryOrder else compareDeterministicTieBreakers(a, b)
                    }
                }
            }
    }
}

/**
 * Returns these inbox thread summaries ordered by [sortMode].
 *
 * When this list has at most one item or is already ordered according to [sortMode],
 * returns this list directly without copying.
 */
fun List<InboxThreadSummary>.sortedForInbox(sortMode: InboxSortMode): List<InboxThreadSummary> {
    if (size <= 1) return this
    if (sortMode == InboxSortMode.SENDER_A_Z) {
        return sortedBySenderAZ()
    }
    val comparator = sortMode.comparator()
    return if (isSortedWith(comparator)) this else sortedWith(comparator)
}

private class SenderSortEntry(
    val thread: InboxThreadSummary,
    val normalizedSenderKey: String?,
)

private val SENDER_SORT_ENTRY_COMPARATOR: Comparator<SenderSortEntry> =
    Comparator { a, b ->
        val threadA = a.thread
        val threadB = b.thread
        when {
            threadA.isPinned != threadB.isPinned -> if (threadA.isPinned) -1 else 1
            threadA.isPinned -> {
                val pinnedOrder = threadB.pinnedAtMillis.compareTo(threadA.pinnedAtMillis)
                if (pinnedOrder != 0) pinnedOrder else compareDeterministicTieBreakers(threadA, threadB)
            }
            else -> {
                val senderOrder =
                    a.normalizedSenderKey.orEmpty().compareTo(b.normalizedSenderKey.orEmpty())
                if (senderOrder != 0) senderOrder else compareDeterministicTieBreakers(threadA, threadB)
            }
        }
    }

private fun List<InboxThreadSummary>.sortedBySenderAZ(): List<InboxThreadSummary> {
    val entries =
        Array(size) { index ->
            val thread = this[index]
            SenderSortEntry(
                thread = thread,
                normalizedSenderKey = if (thread.isPinned) null else normalizedSenderSortKey(thread),
            )
        }
    if (entries.isSortedWith(SENDER_SORT_ENTRY_COMPARATOR)) {
        return this
    }
    entries.sortWith(SENDER_SORT_ENTRY_COMPARATOR)
    return List(entries.size) { index -> entries[index].thread }
}

private fun <T> List<T>.isSortedWith(comparator: Comparator<T>): Boolean {
    for (index in 1 until size) {
        if (comparator.compare(this[index - 1], this[index]) > 0) {
            return false
        }
    }
    return true
}

private fun <T> Array<T>.isSortedWith(comparator: Comparator<T>): Boolean {
    for (index in 1 until size) {
        if (comparator.compare(this[index - 1], this[index]) > 0) {
            return false
        }
    }
    return true
}

private fun normalizedSenderSortKey(thread: InboxThreadSummary): String =
    thread.displayTitle
        .trim()
        .ifEmpty { thread.senderAddress.trim() }
        .lowercase(Locale.ROOT)

private fun compareDeterministicTieBreakers(
    a: InboxThreadSummary,
    b: InboxThreadSummary,
): Int {
    val timestampOrder = b.timestampEpochMs.compareTo(a.timestampEpochMs)
    return if (timestampOrder != 0) {
        timestampOrder
    } else {
        a.threadKey.compareTo(b.threadKey)
    }
}
