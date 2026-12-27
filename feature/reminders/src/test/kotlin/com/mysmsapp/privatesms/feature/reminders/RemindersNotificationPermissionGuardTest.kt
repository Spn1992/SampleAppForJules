package com.mysmsapp.privatesms.feature.reminders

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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class RemindersNotificationPermissionGuardTest {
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
    fun remindersScreen_showsBlockedBannerWhenDenied_opensSettings_andClearsOnResumeAfterGrant() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)

        setRemindersContent(
            lifecycleRegistry = lifecycleRegistry,
            state = RemindersUiState(isLoading = false, canScheduleExactAlarms = true, isDirectBootReady = true),
            onRequestNotificationPermission = { permissionRequests.incrementAndGet() },
        )

        assertEquals(0, permissionRequests.get())
        val banner = composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER)
        banner.assertIsDisplayed()
        banner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        val settingsButton = composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON)
        settingsButton.assertIsDisplayed()
        settingsButton.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        settingsButton.assertHeightIsAtLeast(48.dp)
        settingsButton.performClick()
        composeRule.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedIntent?.action)
        assertEquals(app.packageName, startedIntent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertDoesNotExist()
    }

    @Test
    fun createReminderSheet_showsBlockedBanner_requestsPermissionOnSave_savesWhenDenied_andKeepsScreenBanner() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val createdTitles = mutableListOf<String>()

        setRemindersContent(
            lifecycleRegistry = lifecycleRegistry,
            state = RemindersUiState(isLoading = false, canScheduleExactAlarms = true, isDirectBootReady = true),
            onCreateReminder = { title, _, _, _ -> createdTitles.add(title) },
            onRequestNotificationPermission = { callback ->
                permissionRequests.incrementAndGet()
                pendingPermissionCallback = callback
            },
        )

        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()

        val sheetBanner = composeRule.onNodeWithTag(RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_BANNER)
        sheetBanner.assertIsDisplayed()
        sheetBanner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        val sheetSettingsButton =
            composeRule.onNodeWithTag(RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON)
        sheetSettingsButton.assertIsDisplayed()
        sheetSettingsButton.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        sheetSettingsButton.assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("new_reminder_title_input").performScrollTo().performTextInput("Pay electricity bill")
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, permissionRequests.get())
        assertTrue("Reminder save should wait for permission callback", createdTitles.isEmpty())

        // Deny permission -> reminder must still be saved and screen blocked banner remains visible
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()

        assertEquals(listOf("Pay electricity bill"), createdTitles)
        composeRule.onNodeWithTag("new_reminder_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertIsDisplayed()

        // Recover via Android Settings + ON_RESUME
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertDoesNotExist()
    }

    @Test
    fun editReminderSheet_requestsPermissionOnSave_andClearsBannerOnGrant() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val editedIds = mutableListOf<String>()
        val activeReminder = sampleActiveReminder("rem-edit-1")

        setRemindersContent(
            lifecycleRegistry = lifecycleRegistry,
            state =
                RemindersUiState(
                    isLoading = false,
                    canScheduleExactAlarms = true,
                    isDirectBootReady = true,
                    activeReminders = listOf(activeReminder),
                ),
            onEditReminderClick = { id, _, _, _ -> editedIds.add(id) },
            onRequestNotificationPermission = { callback ->
                permissionRequests.incrementAndGet()
                pendingPermissionCallback = callback
            },
        )

        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_more_${activeReminder.reminderId}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_edit_${activeReminder.reminderId}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequests.get())

        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(true) }
        composeRule.waitForIdle()

        assertEquals(listOf(activeReminder.reminderId), editedIds)
        composeRule.onNodeWithTag("new_reminder_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertDoesNotExist()
    }

    @Test
    fun confirmSuggestedReminder_requestsPermission_confirmsWhenDenied_andRecoversOnResume() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val confirmedIds = mutableListOf<String>()
        val suggested = sampleSuggestedReminder("sug-1")

        setRemindersContent(
            lifecycleRegistry = lifecycleRegistry,
            state =
                RemindersUiState(
                    isLoading = false,
                    canScheduleExactAlarms = true,
                    isDirectBootReady = true,
                    suggestedReminders = listOf(suggested),
                ),
            onConfirmSuggestedReminderClick = { confirmedIds.add(it) },
            onRequestNotificationPermission = { callback ->
                permissionRequests.incrementAndGet()
                pendingPermissionCallback = callback
            },
        )

        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag("suggested_confirm_${suggested.reminderId}").performClick()
        composeRule.waitForIdle()

        assertEquals(1, permissionRequests.get())
        assertTrue(confirmedIds.isEmpty())

        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()

        assertEquals(listOf(suggested.reminderId), confirmedIds)
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertIsDisplayed()

        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertDoesNotExist()
    }

    @Test
    fun remindersScreen_whenPermissionGranted_hidesBannerAndConfirmsWithoutPrompting() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)
        val confirmedIds = mutableListOf<String>()
        val suggested = sampleSuggestedReminder("sug-granted")

        setRemindersContent(
            lifecycleRegistry = lifecycleRegistry,
            state =
                RemindersUiState(
                    isLoading = false,
                    canScheduleExactAlarms = true,
                    isDirectBootReady = true,
                    suggestedReminders = listOf(suggested),
                ),
            onConfirmSuggestedReminderClick = { confirmedIds.add(it) },
            onRequestNotificationPermission = { permissionRequests.incrementAndGet() },
        )

        composeRule.onNodeWithTag(RemindersTestTags.NOTIFICATION_PERMISSION_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag("suggested_confirm_${suggested.reminderId}").performClick()
        composeRule.waitForIdle()

        assertEquals(0, permissionRequests.get())
        assertEquals(listOf(suggested.reminderId), confirmedIds)
    }

    @Suppress("LongParameterList")
    private fun setRemindersContent(
        lifecycleRegistry: LifecycleRegistry,
        state: RemindersUiState,
        onConfirmSuggestedReminderClick: (String) -> Unit = {},
        onCreateReminder: (String, ReminderType, Long, String?) -> Unit = { _, _, _, _ -> },
        onEditReminderClick: (String, String, ReminderType, Long) -> Unit = { _, _, _, _ -> },
        onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    ) {
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                MySmsTheme {
                    RemindersScreen(
                        state = state,
                        onConfirmSuggestedReminderClick = onConfirmSuggestedReminderClick,
                        onCreateReminder = onCreateReminder,
                        onEditReminderClick = onEditReminderClick,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                    )
                }
            }
        }
    }

    private fun sampleActiveReminder(id: String): ReminderCardUiModel {
        val futureMillis = System.currentTimeMillis() + 24L * 3_600_000L
        return ReminderCardUiModel(
            reminderId = id,
            title = "Pay broadband bill",
            subtitle = "Airtel · Exact time",
            reminderType = ReminderType.BILL,
            providerName = "Airtel",
            amountPaise = 99_900L,
            referenceCode = null,
            sourceMessageId = null,
            eventEpochMillis = futureMillis,
            triggerEpochMillis = futureMillis,
            scheduleSummary = "Tomorrow, 9:00 AM",
            smartAssistActions = emptyList(),
        )
    }

    private fun sampleSuggestedReminder(id: String): ReminderCardUiModel {
        val futureMillis = System.currentTimeMillis() + 48L * 3_600_000L
        return ReminderCardUiModel(
            reminderId = id,
            title = "Flight AI-505 check-in",
            subtitle = "Detected from SMS · Confirm to enable alert",
            reminderType = ReminderType.TRAVEL,
            providerName = "Air India",
            amountPaise = null,
            referenceCode = "PNR123",
            sourceMessageId = 101L,
            eventEpochMillis = futureMillis,
            triggerEpochMillis = futureMillis,
            scheduleSummary = "In 2 days · Confirm to enable alert",
            smartAssistActions = emptyList(),
        )
    }
}
