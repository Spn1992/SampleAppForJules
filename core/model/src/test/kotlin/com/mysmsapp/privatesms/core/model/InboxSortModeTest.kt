package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class InboxSortModeTest {
    @Test
    fun fromStorageValue_parsesKnownValuesCaseInsensitivelyAndFallsBackToNewestFirst() {
        assertEquals(InboxSortMode.NEWEST_FIRST, InboxSortMode.fromStorageValue("newest_first"))
        assertEquals(InboxSortMode.OLDEST_FIRST, InboxSortMode.fromStorageValue(" OLDEST_FIRST "))
        assertEquals(InboxSortMode.UNREAD_FIRST, InboxSortMode.fromStorageValue("Unread_First"))
        assertEquals(InboxSortMode.SENDER_A_Z, InboxSortMode.fromStorageValue("sender_a_z"))
        assertEquals(InboxSortMode.NEWEST_FIRST, InboxSortMode.fromStorageValue(null))
        assertEquals(InboxSortMode.NEWEST_FIRST, InboxSortMode.fromStorageValue(""))
        assertEquals(InboxSortMode.NEWEST_FIRST, InboxSortMode.fromStorageValue("   "))
        assertEquals(InboxSortMode.NEWEST_FIRST, InboxSortMode.fromStorageValue("unknown_sort"))
    }

    @Test
    fun newestFirst_ordersPinnedByPinnedAtDescThenUnpinnedByTimestampDescAndThreadKeyAsc() {
        val threads =
            listOf(
                thread(key = "t-older", displayTitle = "Zara", timestamp = 1_000L),
                thread(key = "t-tie-b", displayTitle = "Bob", timestamp = 3_000L),
                thread(key = "t-tie-a", displayTitle = "Alice", timestamp = 3_000L),
                thread(key = "t-pin-old", displayTitle = "Pin Old", timestamp = 500L, pinnedAt = 100L),
                thread(key = "t-pin-new", displayTitle = "Pin New", timestamp = 200L, pinnedAt = 900L),
            )

        val ordered = threads.sortedForInbox(InboxSortMode.NEWEST_FIRST).map { it.threadKey }

        assertEquals(
            listOf("t-pin-new", "t-pin-old", "t-tie-a", "t-tie-b", "t-older"),
            ordered,
        )
    }

    @Test
    fun oldestFirst_keepsPinnedFirstThenOrdersUnpinnedByTimestampAscAndThreadKeyAsc() {
        val threads =
            listOf(
                thread(key = "t-newest", displayTitle = "Alice", timestamp = 9_000L),
                thread(key = "t-oldest-b", displayTitle = "Charlie", timestamp = 1_000L),
                thread(key = "t-oldest-a", displayTitle = "Bob", timestamp = 1_000L),
                thread(key = "t-mid", displayTitle = "David", timestamp = 5_000L),
                thread(key = "t-pin-old", displayTitle = "Pin Old", timestamp = 8_000L, pinnedAt = 200L),
                thread(key = "t-pin-new", displayTitle = "Pin New", timestamp = 2_000L, pinnedAt = 700L),
            )

        val ordered = threads.sortedForInbox(InboxSortMode.OLDEST_FIRST).map { it.threadKey }

        assertEquals(
            listOf("t-pin-new", "t-pin-old", "t-oldest-a", "t-oldest-b", "t-mid", "t-newest"),
            ordered,
        )
    }

    @Test
    fun unreadFirst_keepsPinnedFirstThenUnreadBeforeReadOrderedByTimestampDescAndThreadKeyAsc() {
        val threads =
            listOf(
                thread(key = "t-read-new", displayTitle = "Read New", timestamp = 9_000L, unreadCount = 0),
                thread(key = "t-unread-old", displayTitle = "Unread Old", timestamp = 2_000L, unreadCount = 1),
                thread(key = "t-unread-tie-b", displayTitle = "Unread B", timestamp = 4_000L, unreadCount = 5),
                thread(key = "t-unread-tie-a", displayTitle = "Unread A", timestamp = 4_000L, unreadCount = 1),
                thread(key = "t-read-old", displayTitle = "Read Old", timestamp = 1_000L, unreadCount = 0),
                thread(
                    key = "t-pin-read",
                    displayTitle = "Pinned Read",
                    timestamp = 500L,
                    unreadCount = 0,
                    pinnedAt = 300L,
                ),
                thread(
                    key = "t-pin-unread",
                    displayTitle = "Pinned Unread",
                    timestamp = 100L,
                    unreadCount = 2,
                    pinnedAt = 600L,
                ),
            )

        val ordered = threads.sortedForInbox(InboxSortMode.UNREAD_FIRST).map { it.threadKey }

        assertEquals(
            listOf(
                "t-pin-unread",
                "t-pin-read",
                "t-unread-tie-a",
                "t-unread-tie-b",
                "t-unread-old",
                "t-read-new",
                "t-read-old",
            ),
            ordered,
        )
    }

    @Test
    fun senderAZ_comparesDisplayTitleCaseInsensitivelyWithSenderAddressFallbackAndDeterministicTies() {
        val threads =
            listOf(
                thread(key = "t-zoe", displayTitle = "Zoe", timestamp = 9_000L),
                thread(key = "t-bob-older", displayTitle = "bob", timestamp = 1_000L),
                thread(key = "t-bob-newer-b", displayTitle = "Bob", timestamp = 5_000L),
                thread(key = "t-bob-newer-a", displayTitle = "BOB", timestamp = 5_000L),
                thread(key = "t-fallback-addr", displayTitle = "   ", timestamp = 2_000L)
                    .copy(senderAddress = "alpha@bank"),
                thread(
                    key = "t-pin-z",
                    displayTitle = "Zzz Pinned",
                    timestamp = 100L,
                    pinnedAt = 500L,
                ),
            )

        val ordered = threads.sortedForInbox(InboxSortMode.SENDER_A_Z).map { it.threadKey }

        assertEquals(
            listOf(
                "t-pin-z",
                "t-fallback-addr",
                "t-bob-newer-a",
                "t-bob-newer-b",
                "t-bob-older",
                "t-zoe",
            ),
            ordered,
        )
    }

    @Test
    fun pinnedThreadsWithEqualPinnedAt_tieBreakByTimestampDescThenThreadKeyAscAcrossAllModes() {
        val threads =
            listOf(
                thread(key = "p-old", displayTitle = "Alpha", timestamp = 1_000L, pinnedAt = 500L),
                thread(key = "p-tie-b", displayTitle = "Bravo", timestamp = 3_000L, pinnedAt = 500L),
                thread(key = "p-tie-a", displayTitle = "Charlie", timestamp = 3_000L, pinnedAt = 500L),
            )

        for (mode in InboxSortMode.entries) {
            assertEquals(
                "Pinned tie-break failed for $mode",
                listOf("p-tie-a", "p-tie-b", "p-old"),
                threads.sortedForInbox(mode).map { it.threadKey },
            )
        }
    }

    @Test
    fun sortedForInbox_returnsSameInstanceForEmptySingleAndAlreadySortedListsAcrossAllModes() {
        val empty = emptyList<InboxThreadSummary>()
        val single = listOf(thread(key = "t-only", displayTitle = "Solo", timestamp = 1_000L))
        val unsorted =
            listOf(
                thread(key = "t-b", displayTitle = "Zara", timestamp = 1_000L, unreadCount = 0),
                thread(key = "t-a", displayTitle = "  ", timestamp = 2_000L, unreadCount = 2)
                    .copy(senderAddress = " alpha@bank "),
                thread(key = "t-pin-1", displayTitle = "Pin 1", timestamp = 500L, pinnedAt = 100L),
                thread(key = "t-pin-2", displayTitle = "Pin 2", timestamp = 400L, pinnedAt = 200L),
            )

        for (mode in InboxSortMode.entries) {
            assertSame("Empty list should short-circuit for $mode", empty, empty.sortedForInbox(mode))
            assertSame("Single-item list should short-circuit for $mode", single, single.sortedForInbox(mode))

            val sorted = unsorted.sortedWith(mode.comparator())
            assertSame("Already-sorted list should short-circuit for $mode", sorted, sorted.sortedForInbox(mode))
        }
    }

    @Test
    fun sortedForInbox_matchesComparatorForUnsortedTieBreaksBlankTitlesAndAllPinnedLists() {
        val datasets =
            listOf(
                listOf(
                    thread(key = "t-tie-b", displayTitle = "Same", timestamp = 5_000L),
                    thread(key = "t-tie-a", displayTitle = "Same", timestamp = 5_000L),
                    thread(key = "t-older", displayTitle = "Older", timestamp = 4_000L),
                ),
                listOf(
                    thread(key = "t-blank-b", displayTitle = "   ", timestamp = 2_000L)
                        .copy(senderAddress = "  Beta "),
                    thread(key = "t-blank-a", displayTitle = "", timestamp = 2_000L)
                        .copy(senderAddress = "alpha"),
                    thread(key = "t-named", displayTitle = "  Alpha  ", timestamp = 1_000L),
                ),
                listOf(
                    thread(key = "p-1", displayTitle = "Zoe", timestamp = 1_000L, pinnedAt = 100L),
                    thread(key = "p-3", displayTitle = "Amy", timestamp = 3_000L, pinnedAt = 300L),
                    thread(key = "p-2b", displayTitle = "Bob", timestamp = 2_000L, pinnedAt = 300L),
                    thread(key = "p-2a", displayTitle = "Cal", timestamp = 2_000L, pinnedAt = 300L),
                ),
            )

        for (threads in datasets) {
            for (mode in InboxSortMode.entries) {
                val expected = threads.sortedWith(mode.comparator())
                val actual = threads.sortedForInbox(mode)
                assertEquals("Order mismatch for $mode", expected, actual)
                if (threads != expected) {
                    assertNotSame("Unsorted input must not return same instance for $mode", threads, actual)
                }
                assertSame("Re-sorting output should short-circuit for $mode", actual, actual.sortedForInbox(mode))
            }
        }
    }

    @Test
    fun senderAZ_largeInboxMatchesComparatorExactlyAndShortCircuitsWhenSorted() {
        val senders = listOf("Alice", "  bob ", "CHARLIE", "", "   ", "delta", "Echo", "foxtrot")
        val threads =
            List(1_000) { index ->
                val isPinned = index % 25 == 0
                val title = senders[(index * 7 + 3) % senders.size]
                val address = "sender_${(index * 13) % 40}@example.com"
                thread(
                    key = "thread-${(index * 31) % 1_000}-$index",
                    displayTitle = title,
                    timestamp = 1_700_000_000_000L + ((index * 17) % 100) * 1_000L,
                    unreadCount = index % 3,
                    pinnedAt = if (isPinned) 1_700_000_000_000L + ((index * 5) % 20) * 1_000L else null,
                ).copy(senderAddress = address)
            }

        val expected = threads.sortedWith(InboxSortMode.SENDER_A_Z.comparator())
        val actual = threads.sortedForInbox(InboxSortMode.SENDER_A_Z)

        assertEquals(expected, actual)
        assertSame(actual, actual.sortedForInbox(InboxSortMode.SENDER_A_Z))
    }

    private fun thread(
        key: String,
        displayTitle: String,
        timestamp: Long,
        unreadCount: Int = 0,
        pinnedAt: Long? = null,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = key.hashCode().toLong(),
            senderAddress = "+15550100",
            displayTitle = displayTitle,
            avatarInitials = "AB",
            snippet = "Preview",
            isMms = false,
            timestampEpochMs = timestamp,
            formattedTimestamp = "10:00",
            unreadCount = unreadCount,
            isPinned = pinnedAt != null,
            pinnedAtMillis = pinnedAt ?: 0L,
        )
}
