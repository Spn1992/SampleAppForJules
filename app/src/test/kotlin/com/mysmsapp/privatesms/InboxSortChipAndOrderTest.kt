package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxSortChipAndOrderTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sortChip_displaysAllFourOptionsWith48dpTargetsAndReordersThreadsKeepingPinnedFirst() {
        val selectedModes = mutableListOf<InboxSortMode>()
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 4),
                    threads = sampleInboxThreads(),
                    onOpenSettingsClick = {},
                    onSelectSortMode = { selectedModes.add(it) },
                )
            }
        }

        // Default order: Newest first with pinned anchored at top.
        composeRule
            .onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        for (mode in InboxSortMode.entries) {
            composeRule
                .onNodeWithTag(InboxTestTags.sortOption(mode))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }

        // Switch to Oldest first
        composeRule.onNodeWithTag(InboxTestTags.sortOption(InboxSortMode.OLDEST_FIRST)).performClick()
        assertEquals(listOf(InboxSortMode.OLDEST_FIRST), selectedModes)
        assertThreadOrder("t-pinned", "t-oldest-unread", "t-middle-read", "t-newest-read")

        // Switch to Unread first
        composeRule.onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP).performClick()
        composeRule.onNodeWithTag(InboxTestTags.sortOption(InboxSortMode.UNREAD_FIRST)).performClick()
        assertEquals(InboxSortMode.UNREAD_FIRST, selectedModes.last())
        assertThreadOrder("t-pinned", "t-oldest-unread", "t-newest-read", "t-middle-read")

        // Switch to Sender A-Z
        composeRule.onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP).performClick()
        composeRule.onNodeWithTag(InboxTestTags.sortOption(InboxSortMode.SENDER_A_Z)).performClick()
        assertEquals(InboxSortMode.SENDER_A_Z, selectedModes.last())
        assertThreadOrder("t-pinned", "t-oldest-unread", "t-middle-read", "t-newest-read")
    }

    @Test
    fun sortMode_appliesAcrossCategoryTabsAndCustomFolders() {
        val sampleThreads =
            listOf(
                buildThread(key = "t-tx-new", displayTitle = "Zeta Bank", timestamp = 9_000L)
                    .copy(category = SmsCategory.TRANSACTIONS),
                buildThread(key = "t-tx-old", displayTitle = "Alpha Bank", timestamp = 1_000L)
                    .copy(category = SmsCategory.TRANSACTIONS),
                buildThread(key = "t-work-new", displayTitle = "Zoe Work", timestamp = 8_000L)
                    .copy(customFolderName = "Work"),
                buildThread(key = "t-work-old", displayTitle = "Aaron Work", timestamp = 2_000L)
                    .copy(customFolderName = "Work"),
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 4),
                    threads = sampleThreads,
                    customFolders = listOf("Work"),
                    sortMode = InboxSortMode.SENDER_A_Z,
                    onOpenSettingsClick = {},
                )
            }
        }

        // Category tab: Transactions sorted Sender A-Z
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.TRANSACTIONS)).performClick()
        assertThreadOrder("t-tx-old", "t-tx-new")

        // Custom folder: Work sorted Sender A-Z
        composeRule.onNodeWithTag(InboxTestTags.customFolderChip("Work")).performScrollTo().performClick()
        assertThreadOrder("t-work-old", "t-work-new")
    }

    @Test
    fun sortMenu_exposesSelectableGroupRadioSemanticsWithoutDuplicateText() {
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 4),
                    threads = sampleInboxThreads(),
                    sortMode = InboxSortMode.UNREAD_FIRST,
                    onOpenSettingsClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(InboxTestTags.SORT_MENU)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val expectedLabels =
            mapOf(
                InboxSortMode.NEWEST_FIRST to "Newest first",
                InboxSortMode.OLDEST_FIRST to "Oldest first",
                InboxSortMode.UNREAD_FIRST to "Unread first",
                InboxSortMode.SENDER_A_Z to "Sender A-Z",
            )
        for ((mode, label) in expectedLabels) {
            val option = composeRule.onNodeWithTag(InboxTestTags.sortOption(mode))
            option
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(label)))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            if (mode == InboxSortMode.UNREAD_FIRST) {
                option.assertIsSelected()
            } else {
                option.assertIsNotSelected()
            }
        }
    }

    private fun assertThreadOrder(vararg expectedThreadKeys: String) {
        composeRule.waitForIdle()
        val topPositions =
            expectedThreadKeys.map { key ->
                composeRule
                    .onNodeWithTag(InboxTestTags.threadRow(key))
                    .fetchSemanticsNode()
                    .boundsInRoot
                    .top
            }
        for (i in 0 until topPositions.lastIndex) {
            assertTrue(
                "Expected ${expectedThreadKeys[i]} (y=${topPositions[i]}) above " +
                    "${expectedThreadKeys[i + 1]} (y=${topPositions[i + 1]})",
                topPositions[i] < topPositions[i + 1],
            )
        }
    }

    private fun sampleInboxThreads(): List<InboxThreadSummary> =
        listOf(
            buildThread(key = "t-pinned", displayTitle = "Zara Pinned", timestamp = 1_000L, pinnedAt = 500L),
            buildThread(key = "t-newest-read", displayTitle = "Charlie", timestamp = 9_000L),
            buildThread(key = "t-oldest-unread", displayTitle = "Alice", timestamp = 2_000L, unreadCount = 3),
            buildThread(key = "t-middle-read", displayTitle = "Bob", timestamp = 5_000L),
        )

    private fun buildThread(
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
            snippet = "Preview snippet",
            isMms = false,
            timestampEpochMs = timestamp,
            formattedTimestamp = "10:00",
            unreadCount = unreadCount,
            category = SmsCategory.PERSONAL,
            isPinned = pinnedAt != null,
            pinnedAtMillis = pinnedAt ?: 0L,
        )
}
