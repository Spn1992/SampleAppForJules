package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.feature.scheduler.SchedulerScreen
import com.mysmsapp.privatesms.feature.scheduler.SchedulerUiState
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
import java.io.File
import java.io.FileOutputStream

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
    fun `SchedulerScreen hides bottom navigation bar by default and exposes back navigation button`() {
        var backClicks = 0

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerUiState.previewStitchMockupState(),
                    onBackClick = { backClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_back_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Finance").assertDoesNotExist()
        composeRule.onNodeWithText("Search").assertDoesNotExist()
        composeRule.waitForIdle()

        assertEquals(1, backClicks)
    }

    @Test
    fun `navigateToInboxHub returns to single root INBOX without stacking duplicate hub entries`() {
        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = AppRoutes.INBOX,
            ) {
                composable(AppRoutes.INBOX) {}
                composable(AppRoutes.SCHEDULER) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            navController.navigate(AppRoutes.SCHEDULER)
            navController.navigateToInboxHub()
            navController.navigate(AppRoutes.SCHEDULER)
            navController.navigateToInboxHub()
        }
        composeRule.waitForIdle()

        val inboxEntries =
            navController.currentBackStack.value.count { entry ->
                entry.destination.route == AppRoutes.INBOX
            }
        assertEquals(1, inboxEntries)
        assertEquals(AppRoutes.INBOX, navController.currentDestination?.route)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `InboxHomeScreen keeps Reminders, Scheduled SMS, and Prepare switch banner compact and scrollable with threads`() {
        val threads = sampleThreads(15)
        launchCompactInboxScenario(threads = threads) { scenario ->
            val offboardingGuardBounds =
                composeRule
                    .onNodeWithTag("role_banner_offboarding_guard")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
            assertTrue(
                "Collapsed Prepare switch banner should stay compact (<= 64.dp), actual=${offboardingGuardBounds.height}",
                offboardingGuardBounds.height <= 64.dp,
            )

            val remindersBounds =
                composeRule
                    .onNodeWithTag("inbox_open_reminders_card")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
            val schedulerBounds =
                composeRule
                    .onNodeWithTag("inbox_open_scheduler_card")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
            assertTrue("Reminders shortcut should be compact (<= 64.dp)", remindersBounds.height <= 64.dp)
            assertTrue("Scheduled SMS shortcut should be compact (<= 64.dp)", schedulerBounds.height <= 64.dp)

            val firstThreadBounds =
                composeRule
                    .onNodeWithTag(InboxTestTags.threadRow("thread:1"))
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            assertTrue(
                "First thread should start in the upper half (< 420.dp), actual=${firstThreadBounds.top}",
                firstThreadBounds.top < 420.dp,
            )

            saveScreenshot(scenario, File("/tmp/inbox_compact_layout_verification.png"))
            assertTrue(File("/tmp/inbox_compact_layout_verification.png").length() > 0L)

            composeRule
                .onNodeWithTag(InboxTestTags.THREADS_LIST)
                .performScrollToNode(hasTestTag(InboxTestTags.threadRow("thread:15")))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:15")).assertIsDisplayed()
            composeRule.onNodeWithTag("inbox_open_reminders_card").assertDoesNotExist()
            composeRule.onNodeWithTag("role_banner_offboarding_guard").assertDoesNotExist()
        }
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `InboxHomeScreen Prepare switch banner expands details on demand and invokes offboarding action`() {
        var offboardingClicks = 0
        launchCompactInboxScenario(
            threads = sampleThreads(8),
            onOpenGuidedOffboarding = { offboardingClicks++ },
        ) { scenario ->
            composeRule.onNodeWithTag("role_banner_offboarding_details").assertDoesNotExist()

            composeRule.onNodeWithTag("role_banner_open_offboarding_btn").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(1, offboardingClicks)

            composeRule.onNodeWithTag("role_banner_offboarding_toggle_btn").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("role_banner_offboarding_details").assertIsDisplayed()
            composeRule
                .onNodeWithText("Restore hidden messages before switching default SMS app")
                .assertIsDisplayed()

            saveScreenshot(scenario, File("/tmp/inbox_compact_layout_expanded_verification.png"))
            assertTrue(File("/tmp/inbox_compact_layout_expanded_verification.png").length() > 0L)

            composeRule.onNodeWithTag("role_banner_offboarding_toggle_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("role_banner_offboarding_details").assertDoesNotExist()
        }
    }

    private fun sampleThreads(count: Int): List<InboxThreadSummary> =
        (1..count).map { index ->
            InboxThreadSummary(
                threadKey = "thread:$index",
                threadId = index.toLong(),
                senderAddress = "+9198201441${10 + index}",
                displayTitle = "Contact $index",
                avatarInitials = "C$index",
                snippet = "Recent message preview number $index",
                timestampEpochMs = 1_750_000_000_000L - index * 60_000L,
                formattedTimestamp = "10:${index.toString().padStart(2, '0')} AM",
                category = SmsCategory.PERSONAL,
                unreadCount = if (index <= 2) index else 0,
                isMms = false,
            )
        }

    private fun launchCompactInboxScenario(
        threads: List<InboxThreadSummary>,
        onOpenGuidedOffboarding: () -> Unit = {},
        block: (ActivityScenario<ComponentActivity>) -> Unit,
    ) {
        val hiddenInventory =
            VaultTrashInventory(
                vaultConversationCount = 2,
                vaultMessageCount = 5,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 3,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = "Deleted SMS",
                hiddenThreads = emptyList(),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    androidx.compose.ui.platform.ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(darkTheme = false) {
                                InboxHomeScreen(
                                    appName = "MySMSApp",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(threads.size),
                                    onOpenSettingsClick = {},
                                    onOpenGuidedOffboarding = onOpenGuidedOffboarding,
                                    threads = threads,
                                    vaultTrashInventory = hiddenInventory,
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()
            block(scenario)
        }
    }

    private fun saveScreenshot(
        scenario: ActivityScenario<ComponentActivity>,
        destination: File,
    ) {
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val width = decor.width.coerceAtLeast(1)
            val height = decor.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            decor.draw(canvas)
            FileOutputStream(destination).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bitmap.recycle()
        }
    }
}
