package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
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
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxChromeConsolidationAndFabScrollTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun chipRow_placesPrimaryCategoriesAndCustomFoldersBeforeFilterToggles() {
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    threads =
                        listOf(
                            sampleThread(0, unreadCount = 1, failedMessageCount = 1),
                            sampleThread(1, customFolderName = "Work"),
                        ),
                    customFolders = listOf("Work"),
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val allTabBounds = composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES)).getUnclippedBoundsInRoot()
        val personalBounds = composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.PERSONAL)).getUnclippedBoundsInRoot()
        val customBounds = composeRule.onNodeWithTag(InboxTestTags.customFolderChip("Work")).getUnclippedBoundsInRoot()
        val unreadBounds = composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).getUnclippedBoundsInRoot()
        val draftsBounds = composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).getUnclippedBoundsInRoot()
        val failedBounds = composeRule.onNodeWithTag(InboxTestTags.FAILED_FILTER_CHIP).getUnclippedBoundsInRoot()

        assertTrue("Expected All before Personal", allTabBounds.left < personalBounds.left)
        assertTrue("Expected custom folder before Unread toggle", customBounds.right <= unreadBounds.left + 1.dp)
        assertTrue("Expected Unread before Drafts toggle", unreadBounds.left < draftsBounds.left)
        assertTrue("Expected Drafts before Failed toggle", draftsBounds.left < failedBounds.left)
    }

    @Test
    fun dualSimFilterRow_scrollsWithThreadsListAndRetainsRadioSemantics() {
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false),
            )
        val threads = (0 until 25).map { index -> sampleThread(index, simBadgeLabel = if (index % 2 == 0) "SIM 1" else "SIM 2") }

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    availableSims = sims,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ROW).assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.SIM_FILTER_ALL)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST).performScrollToIndex(18)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ROW).assertDoesNotExist()
    }

    @Test
    fun composeFab_collapsesOnScrollDownRestoresAtTopAndHidesInSelectionMode() {
        val threads = (0 until 25).map { index -> sampleThread(index) }
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val expandedFab =
            composeRule
                .onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val expandedWidth = expandedFab.boundsInRoot.width
        assertEquals(listOf("New message"), expandedFab.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(null, expandedFab.config.getOrNull(SemanticsProperties.Text))

        composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST).performScrollToIndex(12)
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val collapsedFab =
            composeRule
                .onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertTrue(
            "Expected collapsed FAB width (${collapsedFab.boundsInRoot.width}) < expanded ($expandedWidth)",
            collapsedFab.boundsInRoot.width < expandedWidth,
        )
        assertEquals(listOf("New message"), collapsedFab.config.getOrNull(SemanticsProperties.ContentDescription))

        composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST).performScrollToIndex(0)
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        val restoredWidth =
            composeRule
                .onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB)
                .fetchSemanticsNode()
                .boundsInRoot.width
        assertTrue("Expected FAB to re-expand at top ($restoredWidth vs $expandedWidth)", abs(restoredWidth - expandedWidth) <= 2f)

        composeRule.onNodeWithTag(InboxTestTags.threadRow(threads.first().threadKey)).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi", fontScale = 2.0f)
    fun topBar_remainsSingleRowAt200PercentScaleWithSortTrigger() {
        var selectedSort = InboxSortMode.DEFAULT
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(1),
                    threads = listOf(sampleThread(0)),
                    sortMode = selectedSort,
                    onSelectSortMode = { selectedSort = it },
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).assertDoesNotExist()
        val sortNode =
            composeRule
                .onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val moreNode = composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(
            "Expected sort trigger and overflow menu on same row",
            abs(sortNode.boundsInRoot.center.y - moreNode.boundsInRoot.center.y) <= 4f,
        )

        composeRule.onNodeWithTag(InboxTestTags.SORT_FILTER_CHIP).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SORT_MENU).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.sortOption(InboxSortMode.UNREAD_FIRST)).performClick()
        assertEquals(InboxSortMode.UNREAD_FIRST, selectedSort)
    }

    private fun sampleThread(
        index: Int,
        unreadCount: Int = 0,
        failedMessageCount: Int = 0,
        customFolderName: String? = null,
        simBadgeLabel: String? = null,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$index",
            threadId = index.toLong() + 1L,
            senderAddress = "+1555010${index.toString().padStart(4, '0')}",
            displayTitle = "Contact $index",
            avatarInitials = "C$index",
            snippet = "Sample conversation message $index",
            timestampEpochMs = 1_765_000_000_000L - index * 60_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = unreadCount,
            isMms = false,
            category = SmsCategory.PERSONAL,
            failedMessageCount = failedMessageCount,
            customFolderName = customFolderName,
            simBadgeLabel = simBadgeLabel,
        )
}
