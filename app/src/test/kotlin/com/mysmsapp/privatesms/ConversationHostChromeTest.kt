package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.settings.SettingsTestTags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationHostChromeTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    fun `shows LostDefaultSmsBanner with custom appName when role is lost and hides it after resume restoration`() {
        val roleController = MutableFakeSmsRoleController(held = false)
        val sorter = RecordingInboxSorter()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        var conversationRoleHeld by mutableStateOf(false)
        var refreshRoleCalls = 0
        var restoreClicks = 0

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    ConversationHostChrome(
                        appName = "CustomBrandSMS",
                        isConversationSmsRoleHeld = conversationRoleHeld,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        onRefreshConversationRoleState = {
                            refreshRoleCalls += 1
                            conversationRoleHeld = roleController.isSmsRoleHeld()
                        },
                        onRequestDefaultSmsRole = { restoreClicks += 1 },
                    ) {
                        Text("Conversation Body", modifier = Modifier.testTag(CONTENT_TAG))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("CustomBrandSMS", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.BANNER_RESTORE_BUTTON).performClick()
        assertEquals(1, restoreClicks)

        // Externally restore default SMS role and resume the host.
        roleController.held = true
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            refreshRoleCalls >= 1 &&
                sorter.syncCalls >= 1 &&
                composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()

        assertTrue(refreshRoleCalls >= 1)
        assertTrue(sorter.syncCalls >= 1)
        assertEquals(0, composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(CONTENT_TAG).assertIsDisplayed()
    }

    @Test
    fun `bubble dismiss mode keeps host open on Undo prevents duplicate trash and closes when dismissed`() {
        var transitionCount = 0
        val restoredBatches = mutableListOf<List<Long>>()
        var refreshedThreadCount = 0
        var dismissHostCount = 0
        lateinit var snackbarHostState: SnackbarHostState

        composeRule.setContent {
            TrashUndoTestHarness(
                dismissMode = TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO,
                onHostStateReady = { snackbarHostState = it },
                transitionToTrash = {
                    transitionCount += 1
                    listOf(501L, 502L)
                },
                restoreTrashedMetaIds = { ids ->
                    restoredBatches += ids
                    true
                },
                onRestored = { refreshedThreadCount += 1 },
                onDismissHost = { dismissHostCount += 1 },
            )
        }
        composeRule.waitForIdle()

        // First tap shows undo snackbar without closing host; second tap while visible is ignored.
        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed()
        assertEquals(0, dismissHostCount)

        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals("Duplicate trash transition must be prevented while snackbar is active", 1, transitionCount)

        // Tapping Undo restores moved IDs, refreshes thread, and keeps host open.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(501L, 502L)), restoredBatches)
        assertEquals(1, refreshedThreadCount)
        assertEquals(0, dismissHostCount)

        // Triggering Trash again and dismissing without Undo invokes onDismissHost.
        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.runOnIdle { snackbarHostState.currentSnackbarData?.dismiss() }
        composeRule.waitForIdle()
        assertEquals(2, transitionCount)
        assertEquals(1, dismissHostCount)
    }

    @Test
    fun `restore failure shows Retry snackbar and retries restore when tapped`() {
        var restoreAttempts = 0
        var refreshedThreadCount = 0
        var dismissHostCount = 0

        composeRule.setContent {
            TrashUndoTestHarness(
                dismissMode = TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO,
                transitionToTrash = { listOf(901L) },
                restoreTrashedMetaIds = {
                    restoreAttempts += 1
                    restoreAttempts >= 2
                },
                onRestored = { refreshedThreadCount += 1 },
                onDismissHost = { dismissHostCount += 1 },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(1, restoreAttempts)
        assertEquals(0, refreshedThreadCount)
        composeRule.onNodeWithText("Could not restore from Recycle Bin.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(2, restoreAttempts)
        assertEquals(1, refreshedThreadCount)
        assertEquals(0, dismissHostCount)
    }

    @Test
    fun `main dismiss mode pops host immediately while showing trash undo snackbar`() {
        val events = mutableListOf<String>()

        composeRule.setContent {
            TrashUndoTestHarness(
                dismissMode = TrashUndoDismissMode.DISMISS_IMMEDIATELY,
                transitionToTrash = {
                    events += "trashed"
                    listOf(77L)
                },
                restoreTrashedMetaIds = {
                    events += "restored"
                    true
                },
                onDismissHost = { events += "popped" },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("trashed", "popped"), events)
        assertFalse(events.contains("restored"))
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("trashed", "popped", "restored"), events)
    }

    @Test
    fun `extended assistive timeout uses indefinite undo and retry snackbars with dismiss action and dismisses bubble host on close`() {
        var dismissHostCount = 0
        var restoreAttempts = 0
        lateinit var snackbarHostState: SnackbarHostState
        val extendedAccessibilityManager =
            object : AccessibilityManager {
                override fun calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis: Long,
                    containsIcons: Boolean,
                    containsText: Boolean,
                    containsControls: Boolean,
                ): Long = 30_000L
            }

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            TrashUndoTestHarness(
                dismissMode = TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO,
                accessibilityManager = extendedAccessibilityManager,
                onHostStateReady = { snackbarHostState = it },
                transitionToTrash = { listOf(801L, 802L) },
                restoreTrashedMetaIds = {
                    restoreAttempts += 1
                    false
                },
                onDismissHost = { dismissHostCount += 1 },
            )
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        // First trash flow: Undo snackbar uses Indefinite duration + dismiss action, and stays visible past 10s.
        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val undoVisuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(undoVisuals)
        assertEquals(SnackbarDuration.Indefinite, undoVisuals?.duration)
        assertTrue(undoVisuals?.withDismissAction == true)

        composeRule.mainClock.advanceTimeBy(15_000L)
        composeRule.waitForIdle()
        assertNotNull("Indefinite undo snackbar must not auto-dismiss", snackbarHostState.currentSnackbarData)
        assertEquals(0, dismissHostCount)

        // Manually dismissing the indefinite snackbar invokes onDismissHost in bubble mode.
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertEquals(1, dismissHostCount)

        // Second trash flow: tapping Undo triggers restore failure and shows Retry snackbar with Indefinite + dismiss action.
        composeRule.onNodeWithTag(TRASH_BUTTON_TAG).performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        assertEquals(1, restoreAttempts)
        val retryVisuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(retryVisuals)
        assertEquals(SnackbarDuration.Indefinite, retryVisuals?.duration)
        assertTrue(retryVisuals?.withDismissAction == true)
        composeRule.onNodeWithText("Could not restore from Recycle Bin.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertEquals(1, dismissHostCount)
    }

    @androidx.compose.runtime.Composable
    @Suppress("LongParameterList")
    private fun TrashUndoTestHarness(
        dismissMode: TrashUndoDismissMode,
        transitionToTrash: suspend () -> List<Long>,
        restoreTrashedMetaIds: suspend (List<Long>) -> Boolean,
        accessibilityManager: AccessibilityManager? = null,
        onRestored: () -> Unit = {},
        onDismissHost: () -> Unit = {},
        onHostStateReady: (SnackbarHostState) -> Unit = {},
    ) {
        MySmsTheme {
            val scope = rememberCoroutineScope()
            val hostState = remember { SnackbarHostState() }.also(onHostStateReady)
            val coordinator =
                remember(hostState, scope, accessibilityManager) {
                    TrashUndoCoordinator(
                        snackbarHostState = hostState,
                        scope = scope,
                        messages = TEST_TRASH_MESSAGES,
                        restoreTrashedMetaIds = restoreTrashedMetaIds,
                        dismissMode = dismissMode,
                        ioDispatcher = Dispatchers.Unconfined,
                        accessibilityManager = accessibilityManager,
                    )
                }
            ConversationHostChrome(
                appName = "MySMSApp",
                isConversationSmsRoleHeld = true,
                smsRoleController = MutableFakeSmsRoleController(held = true),
                backgroundInboxSorter = RecordingInboxSorter(),
                onRefreshConversationRoleState = {},
                onRequestDefaultSmsRole = {},
                snackbarHostState = hostState,
            ) {
                Button(
                    onClick = {
                        coordinator.moveConversationToTrash(
                            transitionToTrash = transitionToTrash,
                            onRestored = onRestored,
                            onDismissHost = onDismissHost,
                        )
                    },
                    modifier = Modifier.testTag(TRASH_BUTTON_TAG),
                ) {
                    Text("Move to Trash")
                }
            }
        }
    }

    private class MutableFakeSmsRoleController(
        var held: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = held

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.action.REQUEST_SMS_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.action.APP_INFO")
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        var syncCalls = 0
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() {
            syncCalls += 1
        }

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class TestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry =
            LifecycleRegistry(this).apply {
                currentState = initialState
            }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    companion object {
        private const val CONTENT_TAG = "conversation_host_chrome_content"
        private const val TRASH_BUTTON_TAG = "conversation_host_chrome_trash_button"
        private val TEST_TRASH_MESSAGES =
            TrashUndoMessages(
                movedToRecycleBin = "Moved to Recycle Bin",
                undoAction = "Undo",
                restoreFailed = "Could not restore from Recycle Bin.",
                retryAction = "Retry",
            )
    }
}
