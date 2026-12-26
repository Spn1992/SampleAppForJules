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

        private fun normalizedSenderSortKey(thread: InboxThreadSummary): String =
            thread.displayTitle
                .trim()
                .ifEmpty { thread.senderAddress.trim() }
                .lowercase(Locale.ROOT)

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
    }
}

/**
 * Returns a read-only sorted copy of these inbox thread summaries using [sortMode].
 */
fun List<InboxThreadSummary>.sortedForInbox(sortMode: InboxSortMode): List<InboxThreadSummary> = sortedWith(sortMode.comparator())
