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
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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
        banner.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Notifications are blocked in Android Settings.").assertIsDisplayed()

        val button = composeRule.onNodeWithTag(NotificationPermissionGuardTestTags.OPEN_SETTINGS_BUTTON)
        button.assertIsDisplayed()
        button.assertHeightIsAtLeast(48.dp)
        button.performClick()
        assertEquals(1, openSettingsClicks)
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
