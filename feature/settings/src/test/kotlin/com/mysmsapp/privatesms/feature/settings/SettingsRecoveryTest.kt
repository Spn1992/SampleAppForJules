package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.cash.turbine.test
import com.mysmsapp.privatesms.core.designsystem.component.SafePreviewTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsRecoveryTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `lost ROLE_SMS pauses sorting, triggers role prompt before App Info, and reuses unlock guide in Settings`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val roleController = FakeRoleController(roleHeld = false, isSmsPersistenceEnabled = true)
        val store = FakeCompletedStore()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int = 64
            },
            ioDispatcher = dispatcher,
        )
        val detector = object : InstallSourceDetector {
            override fun classifyInstallSource(): InstallSourceClassification =
                InstallSourceClassification.fromApi33InstallSource(34, 4)

            override fun detectOemSkin(): OemSkin = OemSkin.SAMSUNG
        }

        val vm = SettingsViewModel(
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
        )

        assertEquals(InboxSortingState.PausedDefaultSmsRoleLost, sorter.sortingState.value)

        vm.effects.test {
            // Restore triggers ROLE_SMS request first
            vm.onRestoreDefaultSmsClicked()
            assertEquals(SettingsEffect.LaunchSmsRoleRequest, awaitItem())

            // Blocked return reveals the reused RestrictedSettingsUnlockChecklistContent
            vm.onSmsRoleRequestResult()
            assertTrue(vm.uiState.value.showRestrictedUnlockGuide)

            // Open App Info -> return to foreground -> launches final ROLE_SMS request
            vm.onOpenAppInfoClicked()
            assertEquals(SettingsEffect.OpenAppInfoSettings, awaitItem())

            vm.onForegroundResume()
            assertEquals(SettingsEffect.LaunchSmsRoleRequest, awaitItem())

            // Grant succeeds -> guide closes & background inbox sorting resumes
            roleController.roleHeld = true
            vm.onSmsRoleRequestResult()
            assertFalse(vm.uiState.value.showRestrictedUnlockGuide)
            assertTrue(vm.uiState.value.isSmsRoleHeld)
            assertEquals(InboxSortingState.UpToDate(categorizedMessages = 64), sorter.sortingState.value)
        }
    }

    @Test
    fun `LostDefaultSmsBanner and SettingsScreen render reused unlock guide cleanly`() {
        val sampleState = SettingsUiState(
            isSmsPersistenceEnabled = true,
            isSmsRoleHeld = false,
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 4),
            selectedOemSkin = OemSkin.PIXEL,
            showRestrictedUnlockGuide = true,
            hasTriggeredRecoveryRolePrompt = true,
            sortingState = InboxSortingState.PausedDefaultSmsRoleLost,
        )
        var bannerClicked = false

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column {
                    LostDefaultSmsBanner(
                        appName = "MySMSApp",
                        onRestoreClick = { bannerClicked = true },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    SettingsScreen(
                        uiState = sampleState,
                        onBackClick = {},
                        onRestoreDefaultSmsClick = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Unlock default SMS access").assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.BANNER_RESTORE_BUTTON).performClick()
        assertTrue(bannerClicked)

        saveDecorScreenshot("settings_lost_role_recovery.png")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `SettingsScreen in Safe Preview displays readiness cards and blocks role request prompts when role is not held`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val roleController = FakeRoleController(
            roleHeld = false,
            isSmsPersistenceEnabled = SmsPersistenceCapability.IS_ENABLED,
        )
        val store = FakeCompletedStore()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = store,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int = 64
            },
            ioDispatcher = dispatcher,
        )
        val detector = object : InstallSourceDetector {
            override fun classifyInstallSource(): InstallSourceClassification =
                InstallSourceClassification.fromApi33InstallSource(34, 4)

            override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
        }

        val vm = SettingsViewModel(
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
        )

        assertFalse(vm.uiState.value.isSmsPersistenceEnabled)

        vm.effects.test {
            // Attempting to request ROLE_SMS in Safe Preview is fail-closed
            vm.onRestoreDefaultSmsClicked()
            vm.onManualRetryRoleClicked()
            expectNoEvents()

            vm.onOpenDefaultAppsSettingsClicked()
            assertEquals(SettingsEffect.OpenDefaultAppsSettings, awaitItem())
        }

        val currentUiState = vm.uiState.value
        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                SettingsScreen(
                    uiState = currentUiState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SafePreviewTestTags.SETTINGS_SAFE_PREVIEW_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("Safe Preview Mode: Current SMS app stays active").assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.READINESS_CARD_ZERO_LOSS).assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.READINESS_CARD_SHARE_LINKS).assertIsDisplayed()

        // No role-request button or misleading active claim
        assertEquals(
            0,
            composeRule.onAllNodesWithTag(SettingsTestTags.SETTINGS_RESTORE_ROLE_BUTTON).fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Default SMS app: Active").fetchSemanticsNodes().size,
        )

        saveDecorScreenshot("safe_preview_settings.png")
    }

    @Test
    fun `SettingsScreen displays blocking role-handoff card when legacy install still holds ROLE_SMS`() {
        val legacyHeldRoleState = SettingsUiState(
            isSmsRoleHeld = true,
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 4),
            selectedOemSkin = OemSkin.PIXEL,
            sortingState = InboxSortingState.PausedDefaultSmsRoleLost,
        )
        val defaultAppsClicks = AtomicInteger(0)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                SettingsScreen(
                    uiState = legacyHeldRoleState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenDefaultAppsClick = { defaultAppsClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SafePreviewTestTags.BLOCKING_ROLE_HANDOFF_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Default SMS role disabled for data safety").assertIsDisplayed()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Default SMS app: Active").fetchSemanticsNodes().size,
        )

        saveDecorScreenshot("blocking_role_handoff_settings.png")

        composeRule.onNodeWithTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON).performClick()
        assertEquals(1, defaultAppsClicks.get())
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

    private class FakeCompletedStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        private val flow = MutableStateFlow(true)
        override val onboardingState: StateFlow<OnboardingCompletionState> = state
        override val isOnboardingCompleted: StateFlow<Boolean> = flow
        override fun isOnboardingCompletedSync(): Boolean = true
        override suspend fun markOnboardingCompleted() = Unit
        override suspend fun resetOnboarding() = Unit
    }

    private class FakeRoleController(
        var roleHeld: Boolean,
        override val isSmsPersistenceEnabled: Boolean = true,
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
}
