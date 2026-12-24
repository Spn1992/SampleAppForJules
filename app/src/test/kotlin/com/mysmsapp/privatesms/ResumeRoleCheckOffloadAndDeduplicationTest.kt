package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.feature.settings.SettingsTestTags
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ResumeRoleCheckOffloadAndDeduplicationTest {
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
    @Suppress("LongMethod")
    fun `MainActivity host and hosted ConversationHostChrome run zero main-thread role checks and at most two IO checks`() {
        val workerPrefix = "role-resume-io"
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "$workerPrefix-1")
            }
        val ioDispatcher = executor.asCoroutineDispatcher()
        try {
            val roleController = RecordingSmsRoleController(held = true)
            val onboardingStore = RecordingOnboardingStateStore(OnboardingCompletionState.Completed)
            val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
            val sorterScheduler = TestCoroutineScheduler()
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = onboardingStore,
                    smsRoleController = roleController,
                    accessGuard = accessGuard,
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = 3
                        },
                    ioDispatcher = StandardTestDispatcher(sorterScheduler),
                )
            val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
            val conversationRefreshCount = AtomicInteger(0)
            var observedRoleHeld by mutableStateOf(true)
            var roleRefreshTrigger by mutableIntStateOf(0)

            composeRule.setContent {
                val hostScope = rememberCoroutineScope()
                val coordinator =
                    remember(hostScope, ioDispatcher) {
                        AsyncRoleRefreshCoordinator(
                            scope = hostScope,
                            ioDispatcher = ioDispatcher,
                        )
                    }
                MySmsTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        HostRoleResumeRefreshEffect(
                            onboardingState = OnboardingCompletionState.Completed,
                            smsRoleController = roleController,
                            backgroundInboxSorter = sorter,
                            roleRefreshCoordinator = coordinator,
                            currentIsRoleHeld = { observedRoleHeld },
                            onRoleStateUpdated = { currentlyHeld, _ ->
                                observedRoleHeld = currentlyHeld
                            },
                        )
                        ConversationHostChrome(
                            appName = "MySMSApp",
                            isConversationSmsRoleHeld = observedRoleHeld,
                            smsRoleController = roleController,
                            backgroundInboxSorter = sorter,
                            onRefreshConversationRoleState = { conversationRefreshCount.incrementAndGet() },
                            onRequestDefaultSmsRole = {},
                            hostIsSmsRoleHeld = observedRoleHeld,
                            roleRefreshTrigger = roleRefreshTrigger,
                            ioDispatcher = ioDispatcher,
                        ) {
                            Text("Conversation Body", modifier = Modifier.testTag(CONTENT_TAG))
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            // Initial composition must not run synchronous role checks or flicker the lost-role banner.
            assertEquals(0, roleController.recordedThreads.size)
            assertEquals(0, onboardingStore.recordedThreads.size)
            assertEquals(0, composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size)

            // Foreground resume while viewing a conversation in MainActivity:
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                roleController.recordedThreads.size >= 2 && conversationRefreshCount.get() >= 1
            }
            composeRule.waitForIdle()

            assertEquals(
                "Expected at most 2 total isSmsRoleHeld() calls (1 host + 1 sorter), got ${roleController.recordedThreads}",
                2,
                roleController.recordedThreads.size,
            )
            assertTrue(
                "Expected zero main-thread isSmsRoleHeld() calls, got ${roleController.recordedThreads}",
                roleController.recordedThreads.none { it.isMainThread },
            )
            assertTrue(
                "Expected all isSmsRoleHeld() calls on worker thread ($workerPrefix), got ${roleController.recordedThreads}",
                roleController.recordedThreads.all { it.threadName.startsWith(workerPrefix) },
            )
            assertEquals(1, onboardingStore.recordedThreads.size)
            assertTrue(onboardingStore.recordedThreads.none { it.isMainThread })
            assertEquals(1, conversationRefreshCount.get())

            // Revoke role in background and resume -> banner appears immediately without main-thread IPC.
            roleController.recordedThreads.clear()
            onboardingStore.recordedThreads.clear()
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            roleController.held = false
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                !observedRoleHeld &&
                    composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size == 1
            }
            composeRule.onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER).assertIsDisplayed()
            assertEquals(2, roleController.recordedThreads.size)
            assertTrue(roleController.recordedThreads.none { it.isMainThread })

            // Restore role in background and resume -> banner disappears.
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            roleController.held = true
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                observedRoleHeld &&
                    composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(0, composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size)

            // Incrementing roleRefreshTrigger while hosted triggers conversation refresh without duplicating IPCs.
            composeRule.waitForIdle()
            roleController.recordedThreads.clear()
            val priorConversationRefreshes = conversationRefreshCount.get()
            composeRule.runOnIdle {
                roleRefreshTrigger += 1
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                conversationRefreshCount.get() > priorConversationRefreshes
            }
            assertEquals(0, roleController.recordedThreads.size)
        } finally {
            ioDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `ConversationHostChrome standalone mode offloads initial and ON_RESUME role checks to ioDispatcher`() {
        val workerPrefix = "bubble-role-io"
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "$workerPrefix-1")
            }
        val ioDispatcher = executor.asCoroutineDispatcher()
        try {
            val roleController = RecordingSmsRoleController(held = false)
            val sorter = RecordingInboxSorter()
            val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
            val refreshCalls = AtomicInteger(0)

            composeRule.setContent {
                MySmsTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        ConversationHostChrome(
                            appName = "MySMSApp",
                            isConversationSmsRoleHeld = true,
                            smsRoleController = roleController,
                            backgroundInboxSorter = sorter,
                            onRefreshConversationRoleState = { refreshCalls.incrementAndGet() },
                            onRequestDefaultSmsRole = {},
                            hostIsSmsRoleHeld = null,
                            ioDispatcher = ioDispatcher,
                        ) {
                            Text("Bubble Conversation", modifier = Modifier.testTag(CONTENT_TAG))
                        }
                    }
                }
            }

            // Initial hydration runs on worker thread and displays LostDefaultSmsBanner once role=false is read.
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size == 1
            }
            assertTrue(roleController.recordedThreads.isNotEmpty())
            assertTrue(roleController.recordedThreads.none { it.isMainThread })
            assertTrue(roleController.recordedThreads.all { it.threadName.startsWith(workerPrefix) })

            // Restore role externally and trigger ON_RESUME.
            roleController.recordedThreads.clear()
            sorter.recordedThreads.clear()
            roleController.held = true
            composeRule.runOnIdle {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                refreshCalls.get() >= 1 &&
                    sorter.recordedThreads.isNotEmpty() &&
                    composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().isEmpty()
            }

            assertEquals(1, roleController.recordedThreads.size)
            assertEquals(1, sorter.recordedThreads.size)
            assertTrue(roleController.recordedThreads.all { !it.isMainThread && it.threadName.startsWith(workerPrefix) })
            assertTrue(sorter.recordedThreads.all { !it.isMainThread && it.threadName.startsWith(workerPrefix) })
        } finally {
            ioDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `AsyncRoleRefreshCoordinator cancels stale in-flight resume refresh so older IO result cannot overwrite newer role state`() {
        val executor = Executors.newFixedThreadPool(2)
        val ioDispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coordinator =
                AsyncRoleRefreshCoordinator(
                    scope = scope,
                    ioDispatcher = ioDispatcher,
                    mainDispatcher = Dispatchers.Unconfined,
                )
            val firstStarted = CountDownLatch(1)
            val allowFirstToFinish = CountDownLatch(1)
            val firstExited = CountDownLatch(1)
            val secondFinished = CountDownLatch(1)
            val deliveredResults = CopyOnWriteArrayList<Boolean>()

            val firstJob =
                coordinator.launchResumeRefresh(
                    readRoleAndSync = {
                        firstStarted.countDown()
                        try {
                            allowFirstToFinish.await(5, TimeUnit.SECONDS)
                            false
                        } finally {
                            firstExited.countDown()
                        }
                    },
                    onResultOnMain = { held ->
                        deliveredResults += held
                    },
                )
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            // Simulate rapid pause then resume with newer role=true result.
            coordinator.cancelResumeRefresh()
            assertTrue(firstJob.isCancelled)

            coordinator.launchResumeRefresh(
                readRoleAndSync = { true },
                onResultOnMain = { held ->
                    deliveredResults += held
                    secondFinished.countDown()
                },
            )
            assertTrue(secondFinished.await(5, TimeUnit.SECONDS))

            // Unblock the stale first IO call and ensure its stale `false` result is never delivered.
            allowFirstToFinish.countDown()
            assertTrue(firstExited.await(5, TimeUnit.SECONDS))

            assertEquals(listOf(true), deliveredResults)
        } finally {
            scope.cancel()
            ioDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `rememberInlineDefaultSmsRoleRestoreAction runs role check and syncAuthorizationState on ioDispatcher before callback`() {
        val workerPrefix = "inline-restore-io"
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "$workerPrefix-1")
            }
        val ioDispatcher = executor.asCoroutineDispatcher()
        try {
            val roleController = RecordingSmsRoleController(held = true)
            val sorter = RecordingInboxSorter()
            val refreshInboxThreads = CopyOnWriteArrayList<ThreadRecord>()
            val pickerReturnedRecords = CopyOnWriteArrayList<Pair<Boolean, ThreadRecord>>()

            val registry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        dispatchResult(requestCode, ActivityResult(Activity.RESULT_OK, null))
                    }
                }
            val registryOwner =
                object : ActivityResultRegistryOwner {
                    override val activityResultRegistry: ActivityResultRegistry = registry
                }
            val defaultSmsRoleController =
                Lazy<DefaultSmsRoleController> {
                    DefaultSmsRoleController(ApplicationProvider.getApplicationContext())
                }

            composeRule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    val restoreAction =
                        rememberInlineDefaultSmsRoleRestoreAction(
                            smsRoleController = roleController,
                            defaultSmsRoleController = defaultSmsRoleController,
                            backgroundInboxSorter = sorter,
                            onRefreshInbox = {
                                refreshInboxThreads += captureThread()
                            },
                            onRolePickerReturned = { held ->
                                pickerReturnedRecords += held to captureThread()
                            },
                            onFallbackOpenSettings = {},
                            ioDispatcher = ioDispatcher,
                        )
                    Button(
                        onClick = restoreAction,
                        modifier = Modifier.testTag(RESTORE_BUTTON_TAG),
                    ) {
                        Text("Restore")
                    }
                }
            }

            composeRule.onNodeWithTag(RESTORE_BUTTON_TAG).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                pickerReturnedRecords.isNotEmpty()
            }

            assertEquals(1, roleController.recordedThreads.size)
            assertEquals(1, sorter.recordedThreads.size)
            assertEquals(1, refreshInboxThreads.size)
            assertTrue(roleController.recordedThreads.all { !it.isMainThread && it.threadName.startsWith(workerPrefix) })
            assertTrue(sorter.recordedThreads.all { !it.isMainThread && it.threadName.startsWith(workerPrefix) })
            assertTrue(refreshInboxThreads.all { !it.isMainThread && it.threadName.startsWith(workerPrefix) })

            val (returnedHeld, callbackThread) = pickerReturnedRecords.single()
            assertTrue(returnedHeld)
            assertTrue("Expected onRolePickerReturned on main thread, was $callbackThread", callbackThread.isMainThread)
        } finally {
            ioDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `MainActivity does not query isSmsRoleHeld synchronously during initial composition`() {
        val mainActivityFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
                File("app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt"),
            ).firstOrNull { it.exists() }
        assertTrue("MainActivity.kt must exist", mainActivityFile != null)
        val source = mainActivityFile!!.readText()
        assertFalse(
            "MainActivity must not call smsRoleController.isSmsRoleHeld() synchronously during initial composition",
            source.contains("mutableStateOf(smsRoleController.isSmsRoleHeld())"),
        )
        assertTrue(
            "MainActivity must wire HostRoleResumeRefreshEffect for IO-offloaded resume role checks",
            source.contains("HostRoleResumeRefreshEffect("),
        )
        assertTrue(
            "MainActivity must wire AsyncRoleRefreshCoordinator for stale refresh cancellation",
            source.contains("AsyncRoleRefreshCoordinator("),
        )
    }

    private data class ThreadRecord(
        val threadName: String,
        val isMainThread: Boolean,
    )

    private class RecordingSmsRoleController(
        @Volatile var held: Boolean,
    ) : SmsRoleController {
        val recordedThreads = CopyOnWriteArrayList<ThreadRecord>()

        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean {
            recordedThreads += captureThread()
            return held
        }

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.action.REQUEST_SMS_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.action.APP_INFO")
    }

    private class RecordingOnboardingStateStore(
        initialState: OnboardingCompletionState,
    ) : OnboardingStateStore {
        private val state = MutableStateFlow(initialState)
        val recordedThreads = CopyOnWriteArrayList<ThreadRecord>()

        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState {
            recordedThreads += captureThread()
            return state.value
        }

        override fun isOnboardingCompletedSync(): Boolean {
            recordedThreads += captureThread()
            return state.value == OnboardingCompletionState.Completed
        }

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        val recordedThreads = CopyOnWriteArrayList<ThreadRecord>()
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() {
            recordedThreads += captureThread()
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
        private const val CONTENT_TAG = "resume_role_offload_content"
        private const val RESTORE_BUTTON_TAG = "inline_role_restore_button"

        private fun captureThread(): ThreadRecord =
            ThreadRecord(
                threadName = Thread.currentThread().name,
                isMainThread = Looper.myLooper() == Looper.getMainLooper(),
            )
    }
}
