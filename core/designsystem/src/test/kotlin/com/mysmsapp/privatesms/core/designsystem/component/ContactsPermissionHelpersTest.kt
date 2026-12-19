package com.mysmsapp.privatesms.core.designsystem.component

import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
@Config(sdk = [34])
class ContactsPermissionHelpersTest {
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
    fun findActivity_unwrapsNestedContextWrappersAndReturnsNullForNonActivityContexts() {
        val activity = composeRule.activity
        val wrappedOnce = ContextWrapper(activity)
        val wrappedTwice = ContextWrapper(wrappedOnce)
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val emptyWrapper = ContextWrapper(null)

        assertSame(activity, activity.findActivity())
        assertSame(activity, wrappedOnce.findActivity())
        assertSame(activity, wrappedTwice.findActivity())
        assertNull(appContext.findActivity())
        assertNull(emptyWrapper.findActivity())
    }

    @Test
    fun openAppDetailsSettings_launchesAppDetailsIntentWithNewTaskFlag() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        app.openAppDetailsSettings()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent?.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), startedIntent?.data)
        assertTrue((startedIntent?.flags ?: 0) and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun openAppDetailsSettings_swallowsStartActivityExceptions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val failingContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No settings handler")
            }

        failingContext.openAppDetailsSettings()

        assertNull(Shadows.shadowOf(app).nextStartedActivity)
    }

    @Test
    fun rememberContactsPermissionState_firstRequestLaunchesReadContactsAndReportsGrant() {
        val requestedPermissions = mutableListOf<String>()
        val results = mutableListOf<Pair<Boolean, Boolean>>()
        val registryOwner = createPermissionRegistryOwner(requestedPermissions) { true }

        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides registryOwner,
            ) {
                val launchPermissionOrSettings =
                    rememberContactsPermissionState(
                        isPermanentlyDenied = false,
                        onPermissionResult = { granted, permanentlyDenied ->
                            results.add(granted to permanentlyDenied)
                        },
                        onResumeRefresh = {},
                    )
                Button(
                    onClick = launchPermissionOrSettings,
                    modifier = Modifier.testTag("request_contacts"),
                ) {
                    Text("Request")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("request_contacts").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Manifest.permission.READ_CONTACTS), requestedPermissions)
        assertEquals(listOf(true to false), results)
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNull(Shadows.shadowOf(app).nextStartedActivity)
    }

    @Test
    fun rememberContactsPermissionState_permanentDenialFallsBackToAppDetailsSettings() {
        val requestedPermissions = mutableListOf<String>()
        val results = mutableListOf<Pair<Boolean, Boolean>>()
        val registryOwner = createPermissionRegistryOwner(requestedPermissions) { false }
        var isPermanentlyDenied by mutableStateOf(false)

        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides registryOwner,
            ) {
                val launchPermissionOrSettings =
                    rememberContactsPermissionState(
                        isPermanentlyDenied = isPermanentlyDenied,
                        onPermissionResult = { granted, permanentlyDenied ->
                            results.add(granted to permanentlyDenied)
                            isPermanentlyDenied = permanentlyDenied
                        },
                        onResumeRefresh = {},
                    )
                Button(
                    onClick = launchPermissionOrSettings,
                    modifier = Modifier.testTag("request_contacts"),
                ) {
                    Text("Request")
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("request_contacts").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Manifest.permission.READ_CONTACTS), requestedPermissions)
        assertEquals(listOf(false to true), results)

        composeRule.onNodeWithTag("request_contacts").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Manifest.permission.READ_CONTACTS), requestedPermissions)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent?.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), startedIntent?.data)
    }

    @Test
    fun rememberContactsPermissionState_invokesLatestOnResumeRefreshCallback() {
        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        var firstCallbackCount = 0
        var secondCallbackCount = 0
        var useSecondCallback by mutableStateOf(false)

        composeRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides fakeLifecycleOwner,
            ) {
                rememberContactsPermissionState(
                    isPermanentlyDenied = false,
                    onPermissionResult = { _, _ -> },
                    onResumeRefresh =
                        if (useSecondCallback) {
                            { secondCallbackCount++ }
                        } else {
                            { firstCallbackCount++ }
                        },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, firstCallbackCount)
        assertEquals(0, secondCallbackCount)

        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(2, firstCallbackCount)
        assertEquals(0, secondCallbackCount)

        useSecondCallback = true
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(2, firstCallbackCount)
        assertEquals(1, secondCallbackCount)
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
                        if (input is String) {
                            requestedPermissions.add(input)
                        }
                        dispatchResult(requestCode, grantResultProvider())
                    }
                }
        }
}
