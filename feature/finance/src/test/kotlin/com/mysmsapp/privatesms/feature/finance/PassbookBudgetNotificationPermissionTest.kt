package com.mysmsapp.privatesms.feature.finance

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookBudgetNotificationPermissionTest {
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
    fun togglingBudgetAlertsOn_requestsPermissionOnlyOnClick_keepsOffOnDeny_andEnablesOnGrant() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val persistedValues = mutableListOf<Boolean>()

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "December 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    budgetAlertNotificationsEnabled = false,
                    onSetBudgetAlertNotificationsEnabled = { persistedValues += it },
                    onRequestNotificationPermission = { callback ->
                        permissionRequests.incrementAndGet()
                        pendingPermissionCallback = callback
                    },
                )
            }
        }

        val toggle = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_NOTIFICATIONS_TOGGLE)
        toggle.performScrollTo()
        toggle.assertIsOff()
        assertEquals(0, permissionRequests.get())
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER).assertDoesNotExist()

        // Tap toggle ON -> requests permission, stays OFF until result
        toggle.performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequests.get())
        toggle.assertIsOff()
        assertTrue(persistedValues.isEmpty())

        // Deny -> stays OFF, does not persist true, displays inline warning banner with 48dp Settings CTA
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()
        toggle.assertIsOff()
        assertTrue(persistedValues.isEmpty())

        assertBlockedPermissionBannerSemantics()

        // Tap toggle ON again and grant -> turns ON, persists true, clears banner
        toggle.performScrollTo()
        toggle.performClick()
        composeRule.waitForIdle()
        assertEquals(2, permissionRequests.get())
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(true) }
        composeRule.waitForIdle()
        toggle.assertIsOn()
        assertEquals(listOf(true), persistedValues)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER).assertDoesNotExist()
    }

    private fun assertBlockedPermissionBannerSemantics() {
        val banner = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER)
        banner.performScrollTo()
        banner.assertIsDisplayed()
        banner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        val settingsButton = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_OPEN_SETTINGS_BUTTON)
        settingsButton.assertIsDisplayed()
        settingsButton.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        settingsButton.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun preBlockedNotifications_showsBannerImmediately_opensSettings_andClearsOnResumeAfterGrant() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        val permissionRequests = AtomicInteger(0)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                MySmsTheme {
                    PassbookBudgetEditorDialog(
                        initialCategory = null,
                        monthLabel = "December 2026",
                        activeYearMonth = "2026-12",
                        existingBudgets = emptyList(),
                        hideBalances = false,
                        onDismiss = {},
                        onSave = { _, _, _ -> },
                        onClear = { _, _ -> },
                        budgetAlertNotificationsEnabled = true,
                        onSetBudgetAlertNotificationsEnabled = {},
                        onRequestNotificationPermission = { permissionRequests.incrementAndGet() },
                    )
                }
            }
        }

        // Pre-blocked alerts immediately show banner without prompting on launch
        assertEquals(0, permissionRequests.get())
        val banner = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER)
        banner.performScrollTo()
        banner.assertIsDisplayed()

        // Tap Open settings -> launches ACTION_APP_NOTIFICATION_SETTINGS
        val settingsButton = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_OPEN_SETTINGS_BUTTON)
        settingsButton.performClick()
        composeRule.waitForIdle()
        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent?.action)
        assertEquals(app.packageName, startedIntent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))

        // User re-enables notifications in Android Settings and returns -> ON_RESUME clears banner automatically
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ALERT_PERMISSION_BANNER).assertDoesNotExist()
    }
}
