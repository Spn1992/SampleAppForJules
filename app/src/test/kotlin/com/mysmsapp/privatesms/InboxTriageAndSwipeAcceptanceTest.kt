package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxTriageAndSwipeAcceptanceTest {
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
    @Suppress("LongMethod")
    fun `numeric unread badge, pin and star indicators, unread chip, archived Golden Rule, and screenshot capture`() {
        val now = 1_765_500_000_000L
        val sampleThreads =
            listOf(
                InboxThreadSummary(
                    threadKey = "thread:101",
                    threadId = 101L,
                    senderAddress = "+919820144120",
                    displayTitle = "Maa",
                    avatarInitials = "M",
                    snippet = "Did you reach home safely? Let me know.",
                    timestampEpochMs = now - 120_000L,
                    formattedTimestamp = "2m",
                    unreadCount = 3,
                    isMms = false,
                    category = SmsCategory.PERSONAL,
                    isPinned = true,
                    pinnedAtMillis = now,
                    isStarred = true,
                    isArchived = false,
                ),
                InboxThreadSummary(
                    threadKey = "thread:102",
                    threadId = 102L,
                    senderAddress = "AD-HDFCBK-T",
                    displayTitle = "HDFC Bank",
                    avatarInitials = "HB",
                    snippet = "Rs. 1,450.00 debited from A/c XX4821 for Swiggy.",
                    timestampEpochMs = now - 60_000L,
                    formattedTimestamp = "1m",
                    unreadCount = 124,
                    isMms = false,
                    category = SmsCategory.TRANSACTIONS,
                    isPinned = false,
                    isStarred = false,
                    isArchived = false,
                ),
                InboxThreadSummary(
                    threadKey = "thread:103",
                    threadId = 103L,
                    senderAddress = "+919811122233",
                    displayTitle = "Rohan Sharma",
                    avatarInitials = "RS",
                    snippet = "See you at 7pm for dinner!",
                    timestampEpochMs = now - 30_000L,
                    formattedTimestamp = "Just now",
                    unreadCount = 0,
                    isMms = false,
                    category = SmsCategory.PERSONAL,
                    isPinned = false,
                    isStarred = false,
                    isArchived = false,
                ),
                InboxThreadSummary(
                    threadKey = "thread:104",
                    threadId = 104L,
                    senderAddress = "JD-OFFERS-P",
                    displayTitle = "Myntra Offers",
                    avatarInitials = "MO",
                    snippet = "End of season sale: flat 50% off.",
                    timestampEpochMs = now - 10_000L,
                    formattedTimestamp = "Just now",
                    unreadCount = 1,
                    isMms = false,
                    category = SmsCategory.PROMOTIONS,
                    isPinned = false,
                    isStarred = true,
                    isArchived = true,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(4),
                    threads = sampleThreads,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Numeric unread badges (3 and 99+), pin + star indicators visible
        composeRule.onNodeWithTag(InboxTestTags.unreadBadge("thread:101"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("3", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.unreadBadge("thread:102"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("99+", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.pinIndicator("thread:101"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.starIndicator("thread:101"), useUnmergedTree = true).assertIsDisplayed()

        // Archived thread 104 is reachable in All Messages (Golden Rule)
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:104")).assertIsDisplayed()

        // Capture verification screenshot of Inbox home with badges, pin/star, and Unread chip
        captureActivityScreenshot("/tmp/inbox_triage_unread_pinned.png")

        // Unread filter chip composes with active tab: All Messages has 3 unread threads (101, 102, 104)
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("Unread (3)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:101")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:103")).assertDoesNotExist()

        // Turn off Unread filter and switch to Promotions -> archived thread 104 must NOT appear
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performClick()
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.PROMOTIONS)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:104")).assertDoesNotExist()

        // Switch to Starred -> unarchived starred 101 appears, archived starred 104 does NOT appear
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.STARRED)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:101")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:104")).assertDoesNotExist()

        // Switch to Archived -> archived thread 104 appears, unarchived 101 does NOT appear
        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ARCHIVED)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:104")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:101")).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod", "ktlint:standard:max-line-length")
    fun `bulk selection bar triggers Pin, Star, Archive, Move To sheet, disables Mark Read when ROLE_SMS lost, and exposes TalkBack customActions`() {
        val now = 1_765_500_000_000L
        val thread =
            InboxThreadSummary(
                threadKey = "thread:201",
                threadId = 201L,
                senderAddress = "AD-HDFCBK-T",
                displayTitle = "HDFC Bank",
                avatarInitials = "HB",
                snippet = "Your statement is ready",
                timestampEpochMs = now,
                formattedTimestamp = "Just now",
                unreadCount = 2,
                isMms = false,
                category = SmsCategory.TRANSACTIONS,
            )

        var pinnedCount = 0
        var starredCount = 0
        var archivedCount = 0
        var movedCategory: SmsCategory? = null
        var movedScope: RuleScope? = null
        var undoClicked = false
        var roleHeld by mutableStateOf(false)
        val statusBanner = "Archived HDFC Bank"

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = roleHeld,
                    sortingState = InboxSortingState.UpToDate(1),
                    threads = listOf(thread),
                    onOpenSettingsClick = {},
                    statusBannerMessage = statusBanner,
                    onUndoStatusBanner = { undoClicked = true },
                    leftSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                    rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    onTogglePinThreads = { targets, _ -> pinnedCount = targets.size },
                    onToggleStarThreads = { targets, _ -> starredCount = targets.size },
                    onToggleArchiveThreads = { targets, _ -> archivedCount = targets.size },
                    onMoveThreadsToCategory = { _, cat, scope ->
                        movedCategory = cat
                        movedScope = scope
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Verify Undo banner button works
        composeRule.onNodeWithTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON).assertIsDisplayed().performClick()
        assertTrue(undoClicked)

        // Verify TalkBack custom accessibility actions exist for swipe gestures on InboxThreadRow
        val rowNode = composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).fetchSemanticsNode()
        val customActions = rowNode.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }
        assertTrue(
            "Expected TalkBack custom actions for swipe gestures, found: ${customActions.map { it.label }}",
            customActions.any { it.label.contains("Move to", ignoreCase = true) },
        )
        // Invoke TalkBack custom action for Move To and confirm Move-To sheet opens
        val moveToCustomAction = customActions.first { it.label.contains("Move to", ignoreCase = true) }
        composeRule.runOnUiThread { moveToCustomAction.action() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()

        // Long-press thread row to enter bulk selection mode
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()

        // When ROLE_SMS is NOT held, Mark read/unread button must be disabled
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MARK_READ_BUTTON).assertIsNotEnabled()

        // Grant ROLE_SMS -> Mark read/unread becomes enabled
        roleHeld = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MARK_READ_BUTTON).assertIsEnabled()

        // Click Move To -> opens Move-To bottom sheet, capture screenshot, select Promotions & confirm
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SHEET).assertIsDisplayed()
        captureActivityScreenshot("/tmp/inbox_move_to_sheet.png")

        composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.PROMOTIONS)).performClick()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(SmsCategory.PROMOTIONS, movedCategory)
        assertEquals(RuleScope.SIMILAR_MESSAGES, movedScope)

        // Re-select and verify Pin, Star, Archive callbacks
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, pinnedCount)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_STAR_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, starredCount)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_ARCHIVE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, archivedCount)
    }

    private fun captureActivityScreenshot(path: String) {
        composeRule.activityRule.scenario.onActivity { activity ->
            val root = activity.window.decorView.rootView
            if (root.width > 0 && root.height > 0) {
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                root.draw(canvas)
                FileOutputStream(File(path)).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
    }
}
