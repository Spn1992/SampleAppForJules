package com.mysmsapp.privatesms.core.designsystem.component

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationPermissionGuardTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun canPostNotifications_checksBothRuntimePermissionAndOsToggleOnApi33Plus() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        assertFalse(NotificationPermissionGuard.canPostNotifications(app))

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(NotificationPermissionGuard.canPostNotifications(app))

        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        assertFalse(NotificationPermissionGuard.canPostNotifications(app))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S])
    fun canPostNotifications_checksOsToggleBelowApi33() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        assertTrue(NotificationPermissionGuard.canPostNotifications(app))

        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        assertFalse(NotificationPermissionGuard.canPostNotifications(app))
    }

    @Test
    fun openNotificationSettings_launchesNotificationSettingsAndFallsBackToAppDetails() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).clearNextStartedActivities()

        assertTrue(NotificationPermissionGuard.openNotificationSettings(app))
        val started = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started?.action)
        assertEquals(app.packageName, started?.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertTrue((started?.flags ?: 0) and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        val fallbackStarted = mutableListOf<Intent>()
        val fallbackContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent) {
                    if (intent.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                        throw ActivityNotFoundException("No notification settings")
                    }
                    fallbackStarted.add(intent)
                }
            }
        assertTrue(NotificationPermissionGuard.openNotificationSettings(fallbackContext))
        assertEquals(1, fallbackStarted.size)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallbackStarted.single().action)
        assertEquals(Uri.fromParts("package", app.packageName, null), fallbackStarted.single().data)
    }

    @Test
    fun rememberNotificationPermissionGuard_requestsOnlyOnExplicitAction_andRefreshesOnResume() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val requestedPermissions = mutableListOf<String>()
        var nextGrantResult = false
        val registryOwner = createPermissionRegistryOwner(requestedPermissions) { nextGrantResult }
        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        val results = mutableListOf<Boolean>()
        var observedGuard: NotificationPermissionGuardState? = null

        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides registryOwner,
                LocalLifecycleOwner provides fakeLifecycleOwner,
            ) {
                val guard = rememberNotificationPermissionGuard()
                observedGuard = guard
                Button(
                    onClick = { guard.requestPermission { granted -> results.add(granted) } },
                    modifier = Modifier.testTag("request_notifications"),
                ) {
                    Text("Request")
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue("Must not prompt on composition", requestedPermissions.isEmpty())
        assertFalse(observedGuard!!.canPostNotifications)

        composeRule.onNodeWithTag("request_notifications").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requestedPermissions)
        assertEquals(listOf(false), results)
        assertFalse(observedGuard!!.canPostNotifications)

        // User grants permission in Settings and returns to app -> ON_RESUME refreshes state automatically
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertTrue(observedGuard!!.canPostNotifications)

        // Requesting again after grant runs immediately without re-prompting
        nextGrantResult = true
        composeRule.onNodeWithTag("request_notifications").performClick()
        composeRule.waitForIdle()
        assertEquals(1, requestedPermissions.size)
        assertEquals(listOf(false, true), results)
    }

    @Test
    fun notificationPermissionBlockedBanner_meetsTouchTargetLiveRegionAndInvokesSettings() {
        var openSettingsClicks = 0
        composeRule.setContent {
            MySmsTheme {
                NotificationPermissionBlockedBanner(
                    message = "Notifications are blocked in Android Settings.",
                    onOpenSettings = { openSettingsClicks++ },
                )
            }
        }

        val banner = composeRule.onNodeWithTag(NotificationPermissionGuardTestTags.BLOCKED_BANNER)
        banner.assertIsDisplayed()
        banner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Notifications are blocked in Android Settings.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val button = composeRule.onNodeWithTag(NotificationPermissionGuardTestTags.OPEN_SETTINGS_BUTTON)
        button.assertIsDisplayed()
        button.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        button.assertHeightIsAtLeast(48.dp)
        button.performClick()
        assertEquals(1, openSettingsClicks)
    }

    @Test
    fun rememberNotificationPermissionGuard_neverCallsAreNotificationsEnabledOnMainThread() {
        val notificationManager = prepareGrantedPermissionWithOsToggleDisabled()
        val isMainThread = { Looper.myLooper() == Looper.getMainLooper() }
        val checkThreadsIsMain = Collections.synchronizedList(mutableListOf<Boolean>())
        val trackingContext = createTrackingNotificationContext { checkThreadsIsMain.add(isMainThread()) }
        val requestedPermissions = mutableListOf<String>()
        val registryOwner = createPermissionRegistryOwner(requestedPermissions) { true }
        val (lifecycleRegistry, fakeLifecycleOwner) = createResumedLifecycleOwner()
        val refreshedEvents = mutableListOf<Pair<Boolean, Boolean>>()
        val requestCallbackEvents = mutableListOf<Pair<Boolean, Boolean>>()
        var initialCompositionCanPost: Boolean? = null
        var observedGuard: NotificationPermissionGuardState? = null
        val ioDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalContext provides trackingContext,
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    val guard =
                        rememberNotificationPermissionGuard(
                            onPermissionRefreshed = { allowed -> refreshedEvents.add(allowed to isMainThread()) },
                            ioDispatcher = ioDispatcher,
                        )
                    if (initialCompositionCanPost == null) initialCompositionCanPost = guard.canPostNotifications
                    observedGuard = guard
                    Button(
                        onClick = {
                            guard.requestPermission { granted -> requestCallbackEvents.add(granted to isMainThread()) }
                        },
                        modifier = Modifier.testTag("request_notifications_bg"),
                    ) { Text("Request") }
                }
            }
            composeRule.waitForIdle()
            assertEquals("Initial composition must default optimistically to true", true, initialCompositionCanPost)
            assertFalse(observedGuard!!.canPostNotifications)
            assertEquals(listOf(false to true), refreshedEvents)

            composeRule.onNodeWithTag("request_notifications_bg").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), requestedPermissions)
            assertEquals(listOf(false to true), requestCallbackEvents)

            Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
            dispatchPauseAndResume(lifecycleRegistry)
            assertTrue(observedGuard!!.canPostNotifications)
            assertEquals(listOf(false to true, true to true), refreshedEvents)
            assertTrue("Expected at least 3 notification checks to run", checkThreadsIsMain.size >= 3)
            assertTrue("areNotificationsEnabled must never run on Main: $checkThreadsIsMain", checkThreadsIsMain.none { it })
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun rememberNotificationPermissionGuard_coalescesInitialMountAndImmediateOnResumeIntoSingleCheck() {
        val notificationManager = prepareGrantedPermissionWithOsToggleDisabled()
        val notificationChecks = AtomicInteger(0)
        val mainThreadChecks = AtomicInteger(0)
        val trackingContext =
            createTrackingNotificationContext {
                notificationChecks.incrementAndGet()
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadChecks.incrementAndGet()
                }
            }
        val (lifecycleRegistry, fakeLifecycleOwner) = createResumedLifecycleOwner()
        val refreshedValues = mutableListOf<Boolean>()
        var observedGuard: NotificationPermissionGuardState? = null
        val ioDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalContext provides trackingContext,
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    observedGuard =
                        rememberNotificationPermissionGuard(
                            onPermissionRefreshed = { allowed -> refreshedValues.add(allowed) },
                            ioDispatcher = ioDispatcher,
                        )
                }
            }
            composeRule.waitForIdle()

            assertEquals("Already-resumed Activity must perform only one background check", 1, notificationChecks.get())
            assertEquals(0, mainThreadChecks.get())
            assertFalse(observedGuard!!.canPostNotifications)
            assertEquals(listOf(false), refreshedValues)

            Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
            dispatchPauseAndResume(lifecycleRegistry)
            assertEquals(2, notificationChecks.get())
            assertEquals(0, mainThreadChecks.get())
            assertTrue(observedGuard!!.canPostNotifications)
            assertEquals(listOf(false, true), refreshedValues)
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun rememberNotificationPermissionGuard_cancelsInFlightRefreshWhenLeavingComposition() {
        val notificationManager = prepareGrantedPermissionWithOsToggleDisabled()
        val checkNumber = AtomicInteger(0)
        val secondCheckStarted = CountDownLatch(1)
        val allowSecondCheckToFinish = CountDownLatch(1)
        val trackingContext =
            createTrackingNotificationContext {
                if (checkNumber.incrementAndGet() == 2) {
                    secondCheckStarted.countDown()
                    allowSecondCheckToFinish.await(5, TimeUnit.SECONDS)
                }
            }
        val (lifecycleRegistry, fakeLifecycleOwner) = createResumedLifecycleOwner()
        var showGuard by mutableStateOf(true)
        val guardDisposed = CountDownLatch(1)
        val refreshedValues = mutableListOf<Boolean>()
        val ioDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalContext provides trackingContext,
                    LocalLifecycleOwner provides fakeLifecycleOwner,
                ) {
                    if (showGuard) {
                        DisposableEffect(Unit) { onDispose { guardDisposed.countDown() } }
                        rememberNotificationPermissionGuard(
                            onPermissionRefreshed = { allowed -> refreshedValues.add(allowed) },
                            ioDispatcher = ioDispatcher,
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            assertEquals(listOf(false), refreshedValues)

            Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
            composeRule.runOnUiThread {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            assertTrue("Second background check should start", secondCheckStarted.await(5, TimeUnit.SECONDS))

            composeRule.mainClock.autoAdvance = false
            composeRule.runOnUiThread {
                showGuard = false
                Snapshot.sendApplyNotifications()
            }
            composeRule.mainClock.advanceTimeByFrame()
            assertTrue("Guard must leave composition", guardDisposed.await(5, TimeUnit.SECONDS))
            allowSecondCheckToFinish.countDown()
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            assertEquals("Stale callback must not fire after leaving composition", listOf(false), refreshedValues)
        } finally {
            allowSecondCheckToFinish.countDown()
            composeRule.mainClock.autoAdvance = true
            ioDispatcher.close()
        }
    }

    private fun prepareGrantedPermissionWithOsToggleDisabled(): NotificationManager {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        return notificationManager
    }

    private fun createTrackingNotificationContext(onNotificationServiceQueried: () -> Unit): Context =
        object : ContextWrapper(composeRule.activity) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.NOTIFICATION_SERVICE) {
                    onNotificationServiceQueried()
                }
                return super.getSystemService(name)
            }
        }

    private fun createResumedLifecycleOwner(): Pair<LifecycleRegistry, LifecycleOwner> {
        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val owner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        return lifecycleRegistry to owner
    }

    private fun dispatchPauseAndResume(lifecycleRegistry: LifecycleRegistry) {
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
    }

    private fun createPermissionRegistryOwner(
        requestedPermissions: MutableList<String>,
        grantResultProvider: () -> Boolean,
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        requestedPermissions.add(input.toString())
                        dispatchResult(requestCode, grantResultProvider())
                    }
                }
        }
}
