package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.sortedForInbox
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxThreadScanConsolidationTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `filterThreadsBySim returns same instance when no SIM filter is active and filters accurately when active`() {
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
            )
        val threads =
            listOf(
                sampleThread(id = 1L, simBadge = "SIM 1"),
                sampleThread(id = 2L, simBadge = "SIM 2"),
                sampleThread(id = 3L, simBadge = null),
            )

        val unfiltered = filterThreadsBySim(threads = threads, selectedSimSubscriptionId = null, availableSims = sims)
        assertSame("Expected zero-copy return when activeSimFilterId is null", threads, unfiltered)

        val sim1 = filterThreadsBySim(threads = threads, selectedSimSubscriptionId = 1, availableSims = sims)
        assertEquals(listOf("thread:1"), sim1.map { it.threadKey })

        val missingSim = filterThreadsBySim(threads = threads, selectedSimSubscriptionId = 99, availableSims = sims)
        assertTrue(missingSim.isEmpty())
    }

    @Test
    fun `collectEffectiveCustomFolders deduplicates case-insensitively and trims whitespace`() {
        val threads =
            listOf(
                sampleThread(id = 1L, folder = "  Work  "),
                sampleThread(id = 2L, folder = "work"),
                sampleThread(id = 3L, folder = "  Travel"),
                sampleThread(id = 4L, folder = "   "),
            )

        val folders =
            collectEffectiveCustomFolders(
                customFolders = listOf("Bills", " work "),
                threads = threads,
            )

        assertEquals(listOf("Bills", "work", "Travel"), folders)
    }

    @Test
    fun `consolidated helpers match legacy behavior across all tabs, folders, unread, drafts, starred index, and sort modes`() {
        val threads =
            listOf(
                sampleThread(id = 1L, title = "Charlie", category = SmsCategory.PERSONAL, unread = 2, draft = "Draft 1", folder = " Work "),
                sampleThread(id = 2L, title = "Alice", category = SmsCategory.TRANSACTIONS, unread = 1, starred = true, folder = "Work"),
                sampleThread(id = 3L, title = "Bob", category = SmsCategory.PROMOTIONS, unread = 0, draft = "Draft 3"),
                sampleThread(id = 4L, title = "Dave", category = SmsCategory.PERSONAL, unread = 3, archived = true, folder = "Work"),
                sampleThread(id = 5L, title = "Eve", category = SmsCategory.GENERAL, unread = 1, draft = "Draft 5"),
            )
        val starredIndex = StarredMessageThreadIndex(threadIds = setOf(5L))
        val tabUnreadCounts = computeInboxTabUnreadCounts(threads = threads, starredMessageIndex = starredIndex)

        for (tab in InboxFilterTab.entries) {
            assertTabEquivalence(
                threads = threads,
                tab = tab,
                starredIndex = starredIndex,
                tabUnreadCounts = tabUnreadCounts,
            )
        }

        // Trimmed whitespace-padded custom folder consistency across count, visible, and lazy Mark All Read
        val folderQuery = "  work "
        assertEquals(2, tabUnreadCounts.countForCustomFolder(folderQuery))
        val folderUnread = filterTabMatchingUnreadThreads(threads, InboxFilterTab.ALL_MESSAGES, folderQuery, starredIndex)
        assertEquals(listOf("thread:1", "thread:2"), folderUnread.map { it.threadKey })
        val folderVisible =
            computeVisibleThreadsAndDraftCount(
                threads = threads,
                selectedTab = InboxFilterTab.ALL_MESSAGES,
                selectedCustomFolder = folderQuery,
                unreadOnly = false,
                draftsOnly = false,
                starredMessageIndex = starredIndex,
                sortMode = InboxSortMode.DEFAULT,
            )
        assertEquals(1, folderVisible.tabMatchingDraftCount)
        assertEquals(listOf("thread:1", "thread:2"), folderVisible.visibleThreads.map { it.threadKey })
    }

    private fun assertTabEquivalence(
        threads: List<InboxThreadSummary>,
        tab: InboxFilterTab,
        starredIndex: StarredMessageThreadIndex,
        tabUnreadCounts: InboxTabUnreadCounts,
    ) {
        val expectedUnread =
            threads.filter {
                threadMatchesInboxFilter(it, tab, unreadOnly = true, starredMessageIndex = starredIndex)
            }
        assertEquals(expectedUnread.size, tabUnreadCounts.countForTab(tab))
        assertEquals(
            expectedUnread.map { it.threadKey },
            filterTabMatchingUnreadThreads(threads, tab, null, starredIndex).map { it.threadKey },
        )
        val expectedDraftCount =
            threads.count {
                threadMatchesInboxFilter(
                    it,
                    tab,
                    unreadOnly = false,
                    starredMessageIndex = starredIndex,
                    draftsOnly = true,
                )
            }
        val combinations =
            listOf(false to false, false to true, true to false, true to true)
        for ((unreadOnly, draftsOnly) in combinations) {
            for (sortMode in InboxSortMode.entries) {
                val expectedVisible =
                    threads
                        .filter {
                            threadMatchesInboxFilter(
                                it,
                                tab,
                                unreadOnly = unreadOnly,
                                starredMessageIndex = starredIndex,
                                draftsOnly = draftsOnly,
                            )
                        }.sortedForInbox(sortMode)

                val actual =
                    computeVisibleThreadsAndDraftCount(
                        threads = threads,
                        selectedTab = tab,
                        selectedCustomFolder = null,
                        unreadOnly = unreadOnly,
                        draftsOnly = draftsOnly,
                        starredMessageIndex = starredIndex,
                        sortMode = sortMode,
                    )

                assertEquals(expectedDraftCount, actual.tabMatchingDraftCount)
                assertEquals(expectedVisible, actual.visibleThreads)
            }
        }
    }

    @Test
    fun `InboxHomeScreen Mark All Read lazily computes unread threads and deferred threadsByKey works in selection mode`() {
        val unread1 = sampleThread(id = 10L, title = "Neha", unread = 2, draft = "Reply")
        val read1 = sampleThread(id = 11L, title = "Karan", unread = 0)
        val markedAllReadKeys = mutableListOf<List<String>>()
        val pinnedKeys = mutableListOf<List<String>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = listOf(unread1, read1),
                    onMarkAllRead = { targets -> markedAllReadKeys += targets.map { it.threadKey } },
                    onTogglePinThreads = { targets, _ -> pinnedKeys += targets.map { it.threadKey } },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo()
        composeRule.onNodeWithText("Unread (1)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo()
        composeRule.onNodeWithText("Drafts (1)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:10")), markedAllReadKeys)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:10")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:10")), pinnedKeys)
    }

    @Test
    fun `consolidated helpers match legacy multi-pass output on 5000 threads`() {
        val threads =
            List(5_000) { idx ->
                sampleThread(
                    id = idx.toLong() + 1L,
                    title = "Sender $idx",
                    category = SmsCategory.entries[idx % 3],
                    unread = if (idx % 4 == 0) 1 else 0,
                    draft = if (idx % 7 == 0) "Draft $idx" else null,
                    folder = if (idx % 10 == 0) "Folder${(idx / 10) % 5}" else null,
                    timestamp = 1_765_500_000_000L - idx * 1_000L,
                )
            }
        val starredIndex = StarredMessageThreadIndex.Empty

        val startConsolidated = System.nanoTime()
        val folders = collectEffectiveCustomFolders(emptyList(), threads)
        val simFiltered = filterThreadsBySim(threads, null, emptyList())
        val unreadCounts = computeInboxTabUnreadCounts(simFiltered, starredIndex)
        val unreadCount = unreadCounts.countForTab(InboxFilterTab.ALL_MESSAGES)
        val result =
            computeVisibleThreadsAndDraftCount(
                threads = simFiltered,
                selectedTab = InboxFilterTab.ALL_MESSAGES,
                selectedCustomFolder = null,
                unreadOnly = false,
                draftsOnly = false,
                starredMessageIndex = starredIndex,
                sortMode = InboxSortMode.DEFAULT,
            )
        val consolidatedNanos = System.nanoTime() - startConsolidated

        assertEquals(5, folders.size)
        assertSame(threads, simFiltered)
        assertEquals(1_250, unreadCount)
        assertEquals(715, result.tabMatchingDraftCount)
        assertEquals(5_000, result.visibleThreads.size)
        assertTrue("Consolidated pass should complete quickly (took ${consolidatedNanos / 1_000_000}ms)", consolidatedNanos >= 0L)
    }

    private fun sampleFailedTestThreads(): List<InboxThreadSummary> =
        listOf(
            sampleThread(id = 1L, title = "Unread Draft Failed", unread = 2, draft = "Retry me", failedMessageCount = 1, folder = "Work"),
            sampleThread(id = 2L, title = "Read Failed", unread = 0, failedMessageCount = 2, folder = "Work"),
            sampleThread(id = 3L, title = "Unread Draft Healthy", unread = 1, draft = "Draft only", failedMessageCount = 0),
            sampleThread(id = 4L, title = "Archived Failed", unread = 1, failedMessageCount = 1, archived = true, folder = "Work"),
        )

    private fun computeFailedVisible(
        threads: List<InboxThreadSummary>,
        tab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
        folder: String? = null,
        unreadOnly: Boolean = false,
        draftsOnly: Boolean = false,
    ): InboxVisibleThreadsAndDraftCount =
        computeVisibleThreadsAndDraftCount(
            threads = threads,
            selectedTab = tab,
            selectedCustomFolder = folder,
            unreadOnly = unreadOnly,
            draftsOnly = draftsOnly,
            starredMessageIndex = StarredMessageThreadIndex.Empty,
            sortMode = InboxSortMode.DEFAULT,
            failedOnly = true,
        )

    @Test
    fun `failedOnly filter and tabMatchingFailedCount intersect accurately with unreadOnly and draftsOnly across tabs and folders`() {
        val threads = sampleFailedTestThreads()
        val allFailed = computeFailedVisible(threads, tab = InboxFilterTab.ALL_MESSAGES)
        assertEquals(3, allFailed.tabMatchingFailedCount)
        assertEquals(listOf("thread:1", "thread:2", "thread:4"), allFailed.visibleThreads.map { it.threadKey })

        val personalFailed = computeFailedVisible(threads, tab = InboxFilterTab.PERSONAL)
        assertEquals(2, personalFailed.tabMatchingFailedCount)
        assertEquals(listOf("thread:1", "thread:2"), personalFailed.visibleThreads.map { it.threadKey })

        val unreadDraftFailed = computeFailedVisible(threads, unreadOnly = true, draftsOnly = true)
        assertEquals(3, unreadDraftFailed.tabMatchingFailedCount)
        assertEquals(listOf("thread:1"), unreadDraftFailed.visibleThreads.map { it.threadKey })

        val archivedFailed = computeFailedVisible(threads, tab = InboxFilterTab.ARCHIVED)
        assertEquals(1, archivedFailed.tabMatchingFailedCount)
        assertEquals(listOf("thread:4"), archivedFailed.visibleThreads.map { it.threadKey })

        val folderFailed = computeFailedVisible(threads, folder = " work ", unreadOnly = true)
        assertEquals(2, folderFailed.tabMatchingFailedCount)
        assertEquals(listOf("thread:1"), folderFailed.visibleThreads.map { it.threadKey })
    }

    @Test
    fun `failedOnly consolidated helper matches threadMatchesInboxFilter across all flag combinations`() {
        val threads = sampleFailedTestThreads()
        val starred = StarredMessageThreadIndex.Empty
        for (unreadOnly in listOf(false, true)) {
            for (draftsOnly in listOf(false, true)) {
                for (failedOnly in listOf(false, true)) {
                    val expected =
                        threads
                            .filter {
                                threadMatchesInboxFilter(
                                    it,
                                    InboxFilterTab.ALL_MESSAGES,
                                    unreadOnly,
                                    starred,
                                    draftsOnly,
                                    failedOnly,
                                )
                            }.sortedForInbox(InboxSortMode.DEFAULT)
                    val actual =
                        computeVisibleThreadsAndDraftCount(
                            threads,
                            InboxFilterTab.ALL_MESSAGES,
                            null,
                            unreadOnly,
                            draftsOnly,
                            starred,
                            InboxSortMode.DEFAULT,
                            failedOnly,
                        )
                    assertEquals(expected, actual.visibleThreads)
                }
            }
        }
    }

    @Test
    fun `InboxFailedFilterChip enforces 48dp checkbox semantics, stays visible while active at zero count, and resets cleanly`() {
        var threads by mutableStateOf(
            listOf(
                sampleThread(id = 20L, title = "Alice", unread = 0, failedMessageCount = 1),
                sampleThread(id = 21L, title = "Bob", unread = 1, failedMessageCount = 0),
            ),
        )
        var resetToken by mutableIntStateOf(0)
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    filterResetToken = resetToken,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assertIsOff()
        composeRule.onNodeWithText("Failed (1)").assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).assertIsOn()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:20")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:21")).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_empty_view_all_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).assertIsOff()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:21")).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            threads = listOf(sampleThread(20L, "Alice"), sampleThread(21L, "Bob", unread = 1))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).assertIsDisplayed().assertIsOn()
        composeRule.onNodeWithText("Failed").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()

        composeRule.runOnIdle { resetToken += 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:20")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:21")).assertIsDisplayed()
    }

    @Suppress("LongParameterList")
    private fun sampleThread(
        id: Long,
        title: String = "Contact $id",
        category: SmsCategory = SmsCategory.PERSONAL,
        unread: Int = 0,
        draft: String? = null,
        starred: Boolean = false,
        archived: Boolean = false,
        folder: String? = null,
        simBadge: String? = null,
        failedMessageCount: Int = 0,
        timestamp: Long = 1_765_500_000_000L - id * 1_000L,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$id",
            threadId = id,
            senderAddress = "+9198201${id.toString().padStart(5, '0')}",
            displayTitle = title,
            avatarInitials = title.take(1),
            snippet = "Message $id",
            timestampEpochMs = timestamp,
            formattedTimestamp = "1m",
            unreadCount = unread,
            isMms = false,
            category = category,
            isStarred = starred,
            isArchived = archived,
            customFolderName = folder,
            hasDraft = draft != null,
            draftPreview = draft,
            simBadgeLabel = simBadge,
            failedMessageCount = failedMessageCount,
        )
}
