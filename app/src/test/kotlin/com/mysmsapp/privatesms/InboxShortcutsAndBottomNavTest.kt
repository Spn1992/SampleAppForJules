package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.scheduler.SchedulerScreen
import com.mysmsapp.privatesms.feature.scheduler.SchedulerUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxShortcutsAndBottomNavTest {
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
    val composeRule = createComposeRule()

    @Test
    fun `InboxHomeScreen keeps Scheduled SMS and Reminders shortcut cards visible and clickable when threads are populated`() {
        var schedulerClicks = 0
        var remindersClicks = 0

        val populatedThreads =
            (1..12).map { index ->
                InboxThreadSummary(
                    threadKey = "thread:$index",
                    threadId = index.toLong(),
                    senderAddress = "+9198201441${10 + index}",
                    displayTitle = "Contact $index",
                    avatarInitials = "C$index",
                    snippet = "Recent message preview number $index",
                    timestampEpochMs = 1_750_000_000_000L - index * 60_000L,
                    formattedTimestamp = "10:0$index AM",
                    category = SmsCategory.PERSONAL,
                    unreadCount = if (index == 1) 2 else 0,
                    isMms = false,
                )
            }

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(populatedThreads.size),
                    onOpenSettingsClick = {},
                    onOpenRemindersClick = { remindersClicks++ },
                    onOpenSchedulerClick = { schedulerClicks++ },
                    threads = populatedThreads,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST).assertIsDisplayed()

        composeRule
            .onNodeWithTag("inbox_open_scheduler_card")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule
            .onNodeWithTag("inbox_open_reminders_card")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, schedulerClicks)
        assertEquals(1, remindersClicks)
    }

    @Test
    fun `SchedulerScreen bottom navigation Finance and Search tabs dispatch selection callbacks cleanly`() {
        val selectedTabs = mutableListOf<PrimaryBottomNavTab>()

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerUiState.previewStitchMockupState(),
                    onSelectBottomTab = { selectedTabs += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Finance").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Search").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(PrimaryBottomNavTab.FINANCE, PrimaryBottomNavTab.SEARCH),
            selectedTabs,
        )
    }
}
