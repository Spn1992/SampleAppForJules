package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class InboxSelectionAndOverlayRestorationTest {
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

    private fun sampleThreads(): List<InboxThreadSummary> =
        listOf(
            InboxThreadSummary(
                threadKey = "thread_alpha",
                threadId = 101L,
                senderAddress = "+14155550101",
                displayTitle = "Aarav Sharma",
                avatarInitials = "AS",
                snippet = "Are we still on for lunch?",
                category = SmsCategory.PERSONAL,
                formattedTimestamp = "10m",
                isMms = false,
                unreadCount = 1,
                timestampEpochMs = 1_796_425_000_000L,
                draftPreview = "Yes, see you at 1pm",
            ),
            InboxThreadSummary(
                threadKey = "thread_beta",
                threadId = 102L,
                senderAddress = "AD-HDFCBK-S",
                displayTitle = "HDFC Bank",
                avatarInitials = "HB",
                snippet = "Statement ready",
                category = SmsCategory.TRANSACTIONS,
                formattedTimestamp = "1h",
                isMms = false,
                unreadCount = 0,
                timestampEpochMs = 1_796_420_000_000L,
            ),
        )

    @Test
    fun multiSelectAndOverflowMenu_surviveConfigurationChangeRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val threads = sampleThreads()

        restorationTester.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                )
            }
        }
        composeRule.waitForIdle()

        // Enter multi-select with 2 threads and open overflow menu
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread_alpha")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread_beta")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_MENU).assertIsDisplayed()

        // Emulate rotation / process recreation state restoration
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_MENU).assertIsDisplayed()
    }

    @Test
    fun moveToSheet_survivesRestorationAndMovesRestoredTargets() {
        val restorationTester = StateRestorationTester(composeRule)
        val threads = sampleThreads()
        var movedTargets: List<InboxThreadSummary> = emptyList()

        restorationTester.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    onMoveThreadsToCategory = { targets, _, _ -> movedTargets = targets },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread_alpha")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SHEET).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("thread_alpha"), movedTargets.map { it.threadKey })
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    @Test
    fun snoozeSheet_survivesRestorationAndPrunesDisappearedTargets() {
        val restorationTester = StateRestorationTester(composeRule)
        var currentThreads by mutableStateOf(sampleThreads())

        restorationTester.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = currentThreads.size),
                    onOpenSettingsClick = {},
                    threads = currentThreads,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread_alpha")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SNOOZE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()

        composeRule.runOnIdle {
            currentThreads = currentThreads.filterNot { it.threadKey == "thread_alpha" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertDoesNotExist()
    }

    @Test
    fun confirmationDialogs_surviveRestorationAndExecuteAgainstRestoredTargets() {
        val restorationTester = StateRestorationTester(composeRule)
        val threads = sampleThreads()
        var lockedTargets: List<InboxThreadSummary> = emptyList()
        var blockedTargets: List<InboxThreadSummary> = emptyList()
        var discardedDraftTargets: List<InboxThreadSummary> = emptyList()

        restorationTester.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = threads.size),
                    onOpenSettingsClick = {},
                    threads = threads,
                    onLockThreadsToVault = { lockedTargets = it },
                    onBlockThreads = { blockedTargets = it },
                    onDiscardDraftThreads = { discardedDraftTargets = it },
                )
            }
        }
        composeRule.waitForIdle()

        verifyRestoredConfirmDialog(
            restorationTester = restorationTester,
            threadKey = "thread_alpha",
            menuActionTag = InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON,
            dialogTag = InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG,
            confirmTag = InboxTestTags.VAULT_LOCK_CONFIRM_BUTTON,
        )
        assertEquals(listOf("thread_alpha"), lockedTargets.map { it.threadKey })

        verifyRestoredConfirmDialog(
            restorationTester = restorationTester,
            threadKey = "thread_beta",
            menuActionTag = InboxTestTags.SELECTION_BLOCK_BUTTON,
            dialogTag = InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG,
            confirmTag = InboxTestTags.BLOCK_SENDERS_CONFIRM_BUTTON,
        )
        assertEquals(listOf("thread_beta"), blockedTargets.map { it.threadKey })

        verifyRestoredConfirmDialog(
            restorationTester = restorationTester,
            threadKey = "thread_alpha",
            menuActionTag = InboxTestTags.SELECTION_DISCARD_DRAFT_BUTTON,
            dialogTag = InboxTestTags.DISCARD_DRAFT_CONFIRM_DIALOG,
            confirmTag = InboxTestTags.DISCARD_DRAFT_CONFIRM_BUTTON,
        )
        assertEquals(listOf("thread_alpha"), discardedDraftTargets.map { it.threadKey })
    }

    private fun verifyRestoredConfirmDialog(
        restorationTester: StateRestorationTester,
        threadKey: String,
        menuActionTag: String,
        dialogTag: String,
        confirmTag: String,
    ) {
        composeRule.onNodeWithTag(InboxTestTags.threadRow(threadKey)).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(menuActionTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(dialogTag).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(dialogTag).assertIsDisplayed()
        composeRule.onNodeWithTag(confirmTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }
}
