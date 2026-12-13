package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.theme.InMemoryThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsAppearanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `appearance card switches theme modes, toggles dynamic colour, and meets 48dp touch targets`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val themeStore =
                InMemoryThemePreferenceStore(
                    ThemePreferenceState(
                        themePreference = ThemePreference.DARK,
                        dynamicColor = false,
                    ),
                )
            val viewModel = createViewModel(dispatcher = dispatcher, themeStore = themeStore)

            composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
            composeRule.setContent {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                MySmsTheme(
                    themePreference = uiState.themePreference,
                    dynamicColor = uiState.dynamicColor,
                ) {
                    SettingsScreen(
                        uiState = uiState,
                        onBackClick = {},
                        onRestoreDefaultSmsClick = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                        onOpenVaultAndRecycleBinClick = {},
                        onOpenBackupClick = {},
                        onOpenAppLockClick = {},
                        onSelectThemePreference = viewModel::onSelectThemePreference,
                        onToggleDynamicColor = viewModel::onToggleDynamicColor,
                    )
                }
            }
            composeRule.waitForIdle()

            // Verify card and initial Dark state
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertIsDisplayed()
            composeRule
                .onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.DARK))
                .assertIsDisplayed()
                .assertIsSelected()
            composeRule
                .onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH)
                .assertIsDisplayed()
                .assertIsOff()

            // Verify >= 48dp touch targets for every theme segment and switch
            ThemePreference.entries.forEach { option ->
                composeRule
                    .onNodeWithTag(SettingsTestTags.themeOption(option))
                    .assertHeightIsAtLeast(48.dp)
                    .assertWidthIsAtLeast(48.dp)
            }
            val switchNode =
                composeRule
                    .onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH)
                    .fetchSemanticsNode()
            val minTouchPx = with(composeRule.density) { 48.dp.toPx() }
            assertTrue(
                "Expected switch touch height >= 48dp, got " +
                    "${switchNode.touchBoundsInRoot.height}px (min ${minTouchPx}px)",
                switchNode.touchBoundsInRoot.height >= minTouchPx - 1f,
            )
            assertTrue(
                "Expected switch touch width >= 48dp, got " +
                    "${switchNode.touchBoundsInRoot.width}px (min ${minTouchPx}px)",
                switchNode.touchBoundsInRoot.width >= minTouchPx - 1f,
            )

            captureScreenshot("/tmp/settings_dark.png")

            // Switch to AMOLED and toggle Dynamic colour
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.AMOLED)).performClick()
            composeRule.waitForIdle()
            assertEquals(ThemePreference.AMOLED, themeStore.themeState.value.themePreference)
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.AMOLED)).assertIsSelected()

            captureScreenshot("/tmp/settings_amoled.png")

            // Toggle Dynamic colour on
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH).performClick()
            composeRule.waitForIdle()
            assertTrue(themeStore.themeState.value.dynamicColor)
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH).assertIsOn()

            // Switch to Light mode and capture
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DYNAMIC_COLOR_SWITCH).performClick()
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.LIGHT)).performClick()
            composeRule.waitForIdle()
            assertEquals(ThemePreference.LIGHT, themeStore.themeState.value.themePreference)
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.LIGHT)).assertIsSelected()

            captureScreenshot("/tmp/settings_light.png")

            // Switch back to System
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.SYSTEM)).performClick()
            composeRule.waitForIdle()
            assertEquals(ThemePreference.SYSTEM, themeStore.themeState.value.themePreference)
            composeRule.onNodeWithTag(SettingsTestTags.themeOption(ThemePreference.SYSTEM)).assertIsSelected()
        }

    private fun captureScreenshot(path: String) {
        val file = File(path)
        file.parentFile?.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                FileOutputStream(file).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun createViewModel(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        themeStore: InMemoryThemePreferenceStore,
    ): SettingsViewModel {
        val roleController = FakeRoleController(roleHeld = true)
        val onboardingStore = FakeCompletedStore()
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 120
                    },
                ioDispatcher = dispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            themePreferenceStore = themeStore,
        )
    }

    private class FakeCompletedStore : OnboardingStateStore {
        private val flow = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
