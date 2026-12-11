package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SafePreviewTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class FailClosedSmsContainmentAndColdStartTest {

    @get:Rule(order = 0)
    val registerComponentActivityRule = object : TestWatcher() {
        override fun starting(description: Description) {
            // Application release manifests exclude compose-ui-test-manifest; register ComponentActivity
            // with Robolectric before createAndroidComposeRule launches it.
            val context = ApplicationProvider.getApplicationContext<Context>()
            val componentActivityInfo = ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
            shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
        }
    }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `ComposeSmsEntryActivity preserves smsto URI and EXTRA_TEXT when forwarding to external SMS chooser`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val incoming = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:1909")).apply {
            setClass(context, ComposeSmsEntryActivity::class.java)
            putExtra(Intent.EXTRA_TEXT, "Spam report: Unsolicited loan offer, 07/12/2026")
        }

        val controller = Robolectric.buildActivity(ComposeSmsEntryActivity::class.java, incoming).setup()
        val activity = controller.get()

        assertTrue("ComposeSmsEntryActivity should finish after forwarding", activity.isFinishing)

        val startedChooser = shadowOf(activity).nextStartedActivity
        assertNotNull("Expected Intent.ACTION_CHOOSER to be started", startedChooser)
        assertEquals(Intent.ACTION_CHOOSER, startedChooser.action)

        @Suppress("DEPRECATION")
        val excluded = startedChooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)
            ?.filterIsInstance<ComponentName>()
            .orEmpty()
        assertTrue(
            "Chooser must exclude ComposeSmsEntryActivity to prevent chooser self-loop",
            ComponentName(context, ComposeSmsEntryActivity::class.java) in excluded,
        )

        @Suppress("DEPRECATION")
        val targetIntent = startedChooser.getParcelableExtra<Parcelable>(Intent.EXTRA_INTENT) as? Intent
        assertNotNull("Chooser must wrap target SENDTO intent", targetIntent)
        assertEquals(Intent.ACTION_SENDTO, targetIntent!!.action)
        assertEquals(Uri.parse("smsto:1909"), targetIntent.data)
        assertEquals(
            "Spam report: Unsolicited loan offer, 07/12/2026",
            targetIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        )
        assertEquals(
            "Spam report: Unsolicited loan offer, 07/12/2026",
            targetIntent.getStringExtra("sms_body"),
        )
    }

    @Test
    fun `ComposeSmsEntryActivity preserves sms URI and ACTION_SEND address payload when forwarding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val actionSend = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra("address", "+919876543210")
            putExtra(Intent.EXTRA_TEXT, "Shared note via SMS")
        }
        val chooser = ComposeSmsEntryActivity.buildExternalMessagingChooserIntent(context, actionSend)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)

        @Suppress("DEPRECATION")
        val wrapped = chooser.getParcelableExtra<Parcelable>(Intent.EXTRA_INTENT) as Intent
        assertEquals(Intent.ACTION_SENDTO, wrapped.action)
        assertEquals(Uri.parse("smsto:+919876543210"), wrapped.data)
        assertEquals("Shared note via SMS", wrapped.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
        assertEquals("+919876543210", wrapped.getStringExtra("address"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `MainActivityRoot defers mounting NavHost while real DataStoreOnboardingStateStore is Loading then opens Inbox directly`() {
        val tempDir = Files.createTempDirectory("main-cold-start-datastore").toFile()
        val prefsFile = tempDir.resolve("mysms_onboarding_prefs.preferences_pb")

        // 1. Pre-seed persisted DataStore file with onboarding_completed = true (simulating returning user)
        runBlocking {
            val seedScope = CoroutineScope(SupervisorJob())
            val seedStore = PreferenceDataStoreFactory.create(
                scope = seedScope,
                produceFile = { prefsFile },
            )
            seedStore.edit { prefs ->
                prefs[booleanPreferencesKey("onboarding_completed")] = true
            }
            seedScope.cancel()
        }

        // 2. Instantiate real DataStoreOnboardingStateStore on a paused StandardTestDispatcher
        val coldIoDispatcher = StandardTestDispatcher()
        val coldScope = CoroutineScope(SupervisorJob() + coldIoDispatcher)
        try {
            val coldDataStore = PreferenceDataStoreFactory.create(
                scope = coldScope,
                produceFile = { prefsFile },
            )
            val realOnboardingStore = DataStoreOnboardingStateStore(
                dataStore = coldDataStore,
                ioDispatcher = coldIoDispatcher,
            )
            val roleController = FakeAppSmsRoleController(roleHeld = false)
            val sorter = FakeInboxSorter()
            val onboardingMountCount = AtomicInteger(0)

            assertEquals(OnboardingCompletionState.Loading, realOnboardingStore.onboardingState.value)

            composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
            composeRule.setContent {
                MySmsTheme(darkTheme = false) {
                    MainActivityRoot(
                        appName = "MySMSApp",
                        onboardingStateStore = realOnboardingStore,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        backupViewModelProvider = { error("Unused in cold-start test") },
                        onboardingContent = { _, _ ->
                            onboardingMountCount.incrementAndGet()
                            Text("Onboarding Mounted", modifier = Modifier.testTag("test_onboarding_screen"))
                        },
                        settingsContent = { _, _ ->
                            Text("Settings Mounted")
                        },
                    )
                }
            }
            composeRule.waitForIdle()

            // Before DataStore completes disk read: Loading indicator shown, NavHost NOT mounted, Onboarding NEVER shown!
            composeRule.onNodeWithTag(MainActivityTestTags.ONBOARDING_LOADING).assertIsDisplayed()
            assertEquals(
                0,
                composeRule.onAllNodesWithTag(MainActivityTestTags.NAV_HOST).fetchSemanticsNodes().size,
            )
            assertEquals(0, onboardingMountCount.get())

            // 3. Complete DataStore cold-start read -> mounts NavHost directly at AppRoutes.INBOX
            coldIoDispatcher.scheduler.advanceUntilIdle()
            composeRule.waitForIdle()

            assertEquals(OnboardingCompletionState.Completed, realOnboardingStore.onboardingState.value)
            assertEquals(
                0,
                composeRule.onAllNodesWithTag(MainActivityTestTags.ONBOARDING_LOADING).fetchSemanticsNodes().size,
            )
            composeRule.onNodeWithTag(MainActivityTestTags.NAV_HOST).assertIsDisplayed()
            composeRule.onNodeWithTag(SafePreviewTestTags.SETTINGS_SAFE_PREVIEW_CARD).assertIsDisplayed()
            assertEquals(
                "Returning user must never flash Onboarding on cold start",
                0,
                onboardingMountCount.get(),
            )
        } finally {
            coldScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `MainActivityRoot blocks workspace with role-handoff gate when upgraded install holds ROLE_SMS and unlocks on resume`() {
        val completedStore = StaticOnboardingStore(OnboardingCompletionState.Completed)
        val roleController = FakeAppSmsRoleController(roleHeld = true)
        val sorter = FakeInboxSorter()

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                MainActivityRoot(
                    appName = "MySMSApp",
                    onboardingStateStore = completedStore,
                    smsRoleController = roleController,
                    backgroundInboxSorter = sorter,
                    backupViewModelProvider = { error("Unused") },
                )
            }
        }
        composeRule.waitForIdle()

        // Blocking handoff banner shown; workspace bottom navigation tabs blocked
        composeRule.onNodeWithTag(SafePreviewTestTags.BLOCKING_ROLE_HANDOFF_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Switch back to your stock SMS app").assertIsDisplayed()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("nav_tab_MESSAGES").fetchSemanticsNodes().size,
        )

        saveDecorScreenshot("blocking_role_handoff_main.png")

        // One-tap handoff button opens Default Apps Settings
        composeRule.onNodeWithTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.activityRule.scenario.onActivity { activity ->
            val started = shadowOf(activity).nextStartedActivity
            assertNotNull(started)
            assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, started.action)
        }

        // User restores Google Messages in Default Apps Settings and resumes MySMSApp
        roleController.roleHeld = false
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()

        // Blocking handoff clears automatically; Safe Preview workspace opens
        assertEquals(
            0,
            composeRule.onAllNodesWithTag(SafePreviewTestTags.BLOCKING_ROLE_HANDOFF_BANNER).fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithTag("nav_tab_MESSAGES").assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.SETTINGS_SAFE_PREVIEW_CARD).assertIsDisplayed()

        saveDecorScreenshot("safe_preview_inbox_home.png")
    }

    private fun saveDecorScreenshot(fileName: String) {
        val outDir = File(System.getProperty("mysms.screenshotsDir") ?: "/tmp/screenshots")
        outDir.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                FileOutputStream(File(outDir, fileName)).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    private class StaticOnboardingStore(
        initial: OnboardingCompletionState,
    ) : OnboardingStateStore {
        private val state = MutableStateFlow(initial)
        override val completionState: StateFlow<OnboardingCompletionState> = state
        override fun completionStateSync(): OnboardingCompletionState = state.value
        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }
        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class FakeAppSmsRoleController(
        var roleHeld: Boolean,
        override val isSmsPersistenceEnabled: Boolean = SmsPersistenceCapability.IS_ENABLED,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34
        override fun isSmsRoleAvailable(): Boolean = isSmsPersistenceEnabled
        override fun isSmsRoleHeld(): Boolean = roleHeld
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent(): Intent {
            check(isSmsPersistenceEnabled)
            return Intent("TEST_ROLE")
        }
        override fun createAppInfoSettingsIntent(): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class FakeInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.PausedDefaultSmsRoleLost)
        override fun startInitialSortIfAuthorized() = Unit
        override fun syncAuthorizationState() = Unit
    }
}
