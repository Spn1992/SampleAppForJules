package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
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
        composeRule
            .onNode(
                hasText("3") and hasAnyAncestor(hasTestTag(InboxTestTags.unreadBadge("thread:101"))),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.unreadBadge("thread:102"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("99+", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.pinIndicator("thread:101"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.starIndicator("thread:101"), useUnmergedTree = true).assertIsDisplayed()

        // Archived thread 104 is reachable in All Messages (Golden Rule)
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:104")).assertIsDisplayed()

        // Capture verification screenshot of Inbox home with badges, pin/star, and Unread chip
        captureActivityScreenshot("/tmp/inbox_triage_unread_pinned.png")

        // Unread filter chip composes with active tab: All Messages has 3 unread threads (101, 102, 104)
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Unread (3)").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:101")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:103")).assertDoesNotExist()

        // Turn off Unread filter and switch to Promotions -> archived thread 104 must NOT appear
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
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

        // Click Move To via selection More overflow menu -> opens Move-To bottom sheet, capture screenshot, select Promotions & confirm
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SHEET).assertIsDisplayed()
        captureActivityScreenshot("/tmp/inbox_move_to_sheet.png")

        composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.PROMOTIONS)).performClick()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(SmsCategory.PROMOTIONS, movedCategory)
        assertEquals(RuleScope.SIMILAR_MESSAGES, movedScope)

        // Re-select and verify Pin, Star (via More overflow), and Archive (primary action) callbacks
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, pinnedCount)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:201")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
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

    @Test
    fun `InboxSwipeableThreadRow triggers left and right swipe actions and snaps back to Settled`() {
        val thread = sampleSwipeThread()
        val triggeredActions = mutableListOf<Pair<String, InboxSwipeAction>>()

        composeRule.setContent {
            MySmsTheme {
                InboxSwipeableThreadRow(
                    thread = thread,
                    isSelectionMode = false,
                    isSmsRoleHeld = true,
                    leftSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                    rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    onTriggerSwipeAction = { target, action ->
                        triggeredActions += target.threadKey to action
                    },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("swipeable_row_content"),
                    ) {
                        Text(thread.displayTitle)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Left swipe triggers leftSwipeAction and snaps back cleanly to Settled
        composeRule.onNodeWithTag("swipeable_row_content").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(listOf("thread:301" to InboxSwipeAction.MARK_READ_UNREAD), triggeredActions)
        composeRule.onNodeWithTag("swipeable_row_content").assertIsDisplayed()

        // Right swipe works after snap-back reset and triggers rightSwipeAction
        composeRule.onNodeWithTag("swipeable_row_content").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(
            listOf(
                "thread:301" to InboxSwipeAction.MARK_READ_UNREAD,
                "thread:301" to InboxSwipeAction.MOVE_TO,
            ),
            triggeredActions,
        )
        composeRule.onNodeWithTag("swipeable_row_content").assertIsDisplayed()

        // A second left swipe succeeds, confirming dismissState reset back to Settled
        composeRule.onNodeWithTag("swipeable_row_content").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(3, triggeredActions.size)
        assertEquals("thread:301" to InboxSwipeAction.MARK_READ_UNREAD, triggeredActions.last())
    }

    @Test
    fun `InboxSwipeableThreadRow blocks both swipe directions during selection mode`() {
        val thread = sampleSwipeThread()
        val triggeredActions = mutableListOf<InboxSwipeAction>()

        composeRule.setContent {
            MySmsTheme {
                InboxSwipeableThreadRow(
                    thread = thread,
                    isSelectionMode = true,
                    isSmsRoleHeld = true,
                    leftSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                    rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    onTriggerSwipeAction = { _, action -> triggeredActions += action },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("swipeable_row_selection"),
                    ) {
                        Text(thread.displayTitle)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("swipeable_row_selection").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("swipeable_row_selection").performTouchInput { swipeRight() }
        composeRule.waitForIdle()

        assertTrue("Expected no swipe actions during selection mode, got $triggeredActions", triggeredActions.isEmpty())
    }

    @Test
    fun `InboxSwipeableThreadRow gates role-required swipe actions when default SMS role is not held`() {
        val thread = sampleSwipeThread()
        val triggeredActions = mutableListOf<InboxSwipeAction>()

        composeRule.setContent {
            MySmsTheme {
                InboxSwipeableThreadRow(
                    thread = thread,
                    isSelectionMode = false,
                    isSmsRoleHeld = false,
                    leftSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                    rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    onTriggerSwipeAction = { _, action -> triggeredActions += action },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("swipeable_row_role_gated"),
                    ) {
                        Text(thread.displayTitle)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // MARK_READ_UNREAD requires ROLE_SMS and must be blocked when isSmsRoleHeld is false
        composeRule.onNodeWithTag("swipeable_row_role_gated").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertTrue("Expected MARK_READ_UNREAD to be blocked without ROLE_SMS", triggeredActions.isEmpty())

        // MOVE_TO does not require ROLE_SMS and must still trigger and snap back
        composeRule.onNodeWithTag("swipeable_row_role_gated").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(listOf(InboxSwipeAction.MOVE_TO), triggeredActions)
        composeRule.onNodeWithTag("swipeable_row_role_gated").assertIsDisplayed()
    }

    @Test
    fun `InboxSwipeableThreadRow resets dismissState before action fires so re-entering composition does not re-fire onDismiss`() {
        val thread = sampleSwipeThread()
        val triggeredActions = mutableListOf<Pair<String, InboxSwipeAction>>()
        var showRow by mutableStateOf(true)

        composeRule.setContent {
            val saveableStateHolder = rememberSaveableStateHolder()
            MySmsTheme {
                if (showRow) {
                    saveableStateHolder.SaveableStateProvider(thread.threadKey) {
                        InboxSwipeableThreadRow(
                            thread = thread,
                            isSelectionMode = false,
                            isSmsRoleHeld = true,
                            leftSwipeAction = InboxSwipeAction.ARCHIVE,
                            rightSwipeAction = InboxSwipeAction.MOVE_TO_TRASH,
                            onTriggerSwipeAction = { target, action ->
                                triggeredActions += target.threadKey to action
                                // Simulate immediate removal from visibleThreads (e.g. Archive / Trash)
                                showRow = false
                            },
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(72.dp)
                                        .testTag("swipeable_row_reenter"),
                            ) {
                                Text(thread.displayTitle)
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Left swipe triggers ARCHIVE and removes row from composition after dismissState.reset()
        composeRule.onNodeWithTag("swipeable_row_reenter").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(listOf("thread:301" to InboxSwipeAction.ARCHIVE), triggeredActions)
        composeRule.onNodeWithTag("swipeable_row_reenter").assertDoesNotExist()

        // Re-entering composition via SaveableStateProvider must restore Settled and NOT re-fire onDismiss
        showRow = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("swipeable_row_reenter").assertIsDisplayed()
        assertEquals(listOf("thread:301" to InboxSwipeAction.ARCHIVE), triggeredActions)

        // Right swipe triggers MOVE_TO_TRASH, removes row, and re-entering again must NOT re-fire onDismiss
        composeRule.onNodeWithTag("swipeable_row_reenter").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(
            listOf(
                "thread:301" to InboxSwipeAction.ARCHIVE,
                "thread:301" to InboxSwipeAction.MOVE_TO_TRASH,
            ),
            triggeredActions,
        )
        composeRule.onNodeWithTag("swipeable_row_reenter").assertDoesNotExist()

        showRow = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("swipeable_row_reenter").assertIsDisplayed()
        assertEquals(2, triggeredActions.size)
    }

    @Test
    fun `InboxSwipeableThreadRow triggers MUTE and SNOOZE swipe actions without ROLE_SMS`() {
        val thread = sampleSwipeThread()
        val triggeredActions = mutableListOf<InboxSwipeAction>()
        composeRule.setContent {
            MySmsTheme {
                InboxSwipeableThreadRow(
                    thread = thread,
                    isSelectionMode = false,
                    isSmsRoleHeld = false,
                    leftSwipeAction = InboxSwipeAction.MUTE,
                    rightSwipeAction = InboxSwipeAction.SNOOZE,
                    onTriggerSwipeAction = { _, action -> triggeredActions += action },
                ) {
                    Box(Modifier.fillMaxWidth().height(72.dp).testTag("swipeable_mute_snooze")) {
                        Text(thread.displayTitle)
                    }
                }
            }
        }
        composeRule.onNodeWithTag("swipeable_mute_snooze").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("swipeable_mute_snooze").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(listOf(InboxSwipeAction.MUTE, InboxSwipeAction.SNOOZE), triggeredActions)
    }

    private fun sampleSwipeThread(): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:301",
            threadId = 301L,
            senderAddress = "+919820144120",
            displayTitle = "Maa",
            avatarInitials = "M",
            snippet = "Did you reach home safely?",
            timestampEpochMs = 1_765_500_000_000L,
            formattedTimestamp = "2m",
            unreadCount = 1,
            isMms = false,
            category = SmsCategory.PERSONAL,
        )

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
