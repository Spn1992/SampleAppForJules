package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxSelectionIsolationTest {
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

    @After
    fun tearDown() {
        onInboxHomeScreenComposedForTest = null
        onInboxThreadRowComposedForTest = null
    }

    @Test
    fun `toggling second thread recomposes only that row while unselected rows and root skip`() {
        val threads =
            listOf(
                sampleThread("thread:1", 1L, "Alice"),
                sampleThread("thread:2", 2L, "Bob"),
                sampleThread("thread:3", 3L, "Charlie"),
            )
        val rootCompositions = AtomicInteger(0)
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onInboxHomeScreenComposedForTest = { rootCompositions.incrementAndGet() }
        onInboxThreadRowComposedForTest = { key ->
            rowCompositions.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    threads = threads,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    isSmsRoleHeld = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertDoesNotExist()

        val rootAfterFirst = rootCompositions.get()
        val row1AfterFirst = rowCompositions["thread:1"]?.get() ?: 0
        val row2AfterFirst = rowCompositions["thread:2"]?.get() ?: 0
        val row3AfterFirst = rowCompositions["thread:3"]?.get() ?: 0

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:2")).performClick()
        composeRule.waitForIdle()

        assertEquals("InboxHomeScreen root must not recompose on second-row toggle", rootAfterFirst, rootCompositions.get())
        assertEquals("Already-selected row must skip recomposition", row1AfterFirst, rowCompositions["thread:1"]?.get() ?: 0)
        assertEquals("Toggled second row must recompose once", row2AfterFirst + 1, rowCompositions["thread:2"]?.get() ?: 0)
        assertEquals("Unselected third row must skip recomposition", row3AfterFirst, rowCompositions["thread:3"]?.get() ?: 0)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:2")).performClick()
        composeRule.waitForIdle()

        assertEquals("InboxHomeScreen root must not recompose on second-row deselect", rootAfterFirst, rootCompositions.get())
        assertEquals("Already-selected row must skip on deselect", row1AfterFirst, rowCompositions["thread:1"]?.get() ?: 0)
        assertEquals("Deselected second row must recompose once", row2AfterFirst + 2, rowCompositions["thread:2"]?.get() ?: 0)
        assertEquals("Unselected third row must skip on deselect", row3AfterFirst, rowCompositions["thread:3"]?.get() ?: 0)
    }

    @Test
    fun `deselecting final thread and pressing back both exit selection mode cleanly`() {
        val threads =
            listOf(
                sampleThread("thread:1", 1L, "Alice"),
                sampleThread("thread:2", 2L, "Bob"),
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    threads = threads,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    isSmsRoleHeld = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()

        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
    }

    @Test
    fun `missing selected thread during background sync is omitted cleanly from bulk actions`() {
        val thread1 = sampleThread("thread:1", 1L, "Alice")
        val thread2 = sampleThread("thread:2", 2L, "Bob")
        var threads by mutableStateOf(listOf(thread1, thread2))
        var pinnedKeys = emptyList<String>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    threads = threads,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    isSmsRoleHeld = true,
                    onTogglePinThreads = { targets, _ ->
                        pinnedKeys = targets.map { it.threadKey }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:2")).performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle { threads = listOf(thread1) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("thread:1"), pinnedKeys)
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    private fun sampleThread(
        threadKey: String,
        threadId: Long,
        title: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = threadId,
            senderAddress = "+1555000000$threadId",
            displayTitle = title,
            avatarInitials = title.take(2).uppercase(),
            snippet = "Latest message from $title",
            timestampEpochMs = 1_700_000_000_000L + threadId * 1_000L,
            formattedTimestamp = "10:0$threadId AM",
            unreadCount = 1,
            isMms = false,
            category = SmsCategory.PERSONAL,
        )
}
