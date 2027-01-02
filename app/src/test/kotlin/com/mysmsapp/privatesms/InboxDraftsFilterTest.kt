package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxDraftsFilterTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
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
    val composeRule = createComposeRule()

    @Test
    fun threadMatchesInboxFilter_composesDraftsOnlyWithTabAndUnread() {
        val unreadDraft = sampleThread(key = "thread:1", threadId = 1L, unreadCount = 2, draftPreview = "Sending soon")
        val readDraft = sampleThread(key = "thread:2", threadId = 2L, unreadCount = 0, draftPreview = "Invoice reply")
        val unreadNoDraft = sampleThread(key = "thread:3", threadId = 3L, unreadCount = 1, draftPreview = null)

        assertTrue(threadMatchesInboxFilter(unreadDraft, InboxFilterTab.ALL_MESSAGES, unreadOnly = false, draftsOnly = true))
        assertTrue(threadMatchesInboxFilter(readDraft, InboxFilterTab.ALL_MESSAGES, unreadOnly = false, draftsOnly = true))
        assertFalse(threadMatchesInboxFilter(unreadNoDraft, InboxFilterTab.ALL_MESSAGES, unreadOnly = false, draftsOnly = true))

        assertTrue(threadMatchesInboxFilter(unreadDraft, InboxFilterTab.ALL_MESSAGES, unreadOnly = true, draftsOnly = true))
        assertFalse(threadMatchesInboxFilter(readDraft, InboxFilterTab.ALL_MESSAGES, unreadOnly = true, draftsOnly = true))
    }

    @Test
    fun draftsChip_isolatesDraftThreadsKeepsInlineDraftBadgeAndOpensDraftRow() {
        val draftThread =
            sampleThread(
                key = "thread:10",
                threadId = 10L,
                title = "Priya",
                draftPreview = "Let's meet at 5pm",
                unreadCount = 0,
            )
        val normalThread =
            sampleThread(
                key = "thread:11",
                threadId = 11L,
                title = "Bank Alert",
                draftPreview = null,
                unreadCount = 1,
            )
        var openedThread: InboxThreadSummary? = null

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = listOf(draftThread, normalThread),
                    onOpenThreadClick = { openedThread = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
        composeRule.onNodeWithText("Drafts (1)").assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).assertIsOn()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(draftThread.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.draftBadge(draftThread.threadKey), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.draftPreview(draftThread.threadKey), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(normalThread.threadKey)).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(draftThread.threadKey)).performClick()
        assertEquals(draftThread.threadKey, openedThread?.threadKey)
        assertEquals("Let's meet at 5pm", openedThread?.draftPreview)
    }

    @Test
    fun draftsChip_composesWithUnreadCategoryFolderAndSimFilters() {
        val sim1UnreadDraft =
            sampleThread(
                key = "thread:20",
                threadId = 20L,
                title = "Asha",
                unreadCount = 1,
                draftPreview = "Draft 1",
            ).copy(
                category = SmsCategory.PERSONAL,
                customFolderName = "Work",
                simBadgeLabel = "SIM 1",
            )
        val sim2ReadDraft =
            sampleThread(
                key = "thread:21",
                threadId = 21L,
                title = "Vikram",
                unreadCount = 0,
                draftPreview = "Draft 2",
            ).copy(
                category = SmsCategory.TRANSACTIONS,
                customFolderName = "Work",
                simBadgeLabel = "SIM 2",
            )
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = listOf(sim1UnreadDraft, sim2ReadDraft),
                    customFolders = listOf("Work"),
                    availableSims = sims,
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo()
        composeRule.onNodeWithText("Drafts (2)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim1UnreadDraft.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim2ReadDraft.threadKey)).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(2)).performClick()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo()
        composeRule.onNodeWithText("Drafts (1)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim2ReadDraft.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim1UnreadDraft.threadKey)).assertDoesNotExist()
    }

    @Test
    fun clearingLastDraftShowsEmptyStateAndResetButtonRestoresAllMessages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val draftThread =
            sampleThread(
                key = "thread:30",
                threadId = 30L,
                title = "Rohan",
                draftPreview = "Checking invoice",
            )
        val otherThread =
            sampleThread(
                key = "thread:31",
                threadId = 31L,
                title = "Delivery",
                draftPreview = null,
            )
        var currentThreads by mutableStateOf(listOf(draftThread, otherThread))

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = currentThreads,
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(draftThread.threadKey)).assertIsDisplayed()

        composeRule.runOnIdle {
            currentThreads = listOf(draftThread.copy(draftPreview = null, hasDraft = false), otherThread)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_drafts_title, "All Messages"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inbox_empty_view_all_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).assertIsOff()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(draftThread.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(otherThread.threadKey)).assertIsDisplayed()
    }

    private fun sampleThread(
        key: String,
        threadId: Long,
        title: String = "Contact $threadId",
        unreadCount: Int = 0,
        draftPreview: String? = null,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = threadId,
            senderAddress = "+1555000$threadId",
            displayTitle = title,
            avatarInitials = title.take(1),
            snippet = "Latest message for $title",
            isMms = false,
            timestampEpochMs = 1_765_800_000_000L - threadId * 1_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = unreadCount,
            simBadgeLabel = null,
            category = SmsCategory.PERSONAL,
            customFolderName = null,
            draftPreview = draftPreview,
            hasDraft = !draftPreview.isNullOrBlank(),
        )
}
