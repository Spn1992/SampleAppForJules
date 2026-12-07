package com.mysmsapp.privatesms.feature.onboarding

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mysmsapp.privatesms.core.designsystem.component.SafePreviewTestTags
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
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
class OnboardingComposeUiAndScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `AppInfoUnlock screen matches Stitch layout, enforces 48dp touch targets, switches OEM skins, and captures screenshots`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.APP_INFO_UNLOCK,
                installSource = InstallSourceClassification.fromApi33InstallSource(
                    sdkInt = 34,
                    rawPackageSource = 4,
                ),
                selectedOemSkin = OemSkin.PIXEL,
                isOemGuideExpanded = false,
                isSmsPersistenceEnabled = true,
                hasTriggeredInitialRolePrompt = true,
            ),
        )
        val openAppInfoClicks = AtomicInteger(0)
        val retryClicks = AtomicInteger(0)
        val resumeCount = AtomicInteger(0)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                LifecycleResumeEffect(Unit) {
                    resumeCount.incrementAndGet()
                    onPauseOrDispose { }
                }
                OnboardingScreen(
                    uiState = uiState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = { openAppInfoClicks.incrementAndGet() },
                    onRetryRolePromptClick = { retryClicks.incrementAndGet() },
                    onToggleOemGuide = {
                        uiState = uiState.copy(isOemGuideExpanded = !uiState.isOemGuideExpanded)
                    },
                    onSelectOemSkin = { skin ->
                        uiState = uiState.copy(selectedOemSkin = skin, isOemGuideExpanded = true)
                    },
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Verify Stitch design elements & copy
        composeRule.onNodeWithText("Step 4 of 7").assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock default SMS access").assertIsDisplayed()
        composeRule.onNodeWithText("1. Triggered SMS role prompt").assertIsDisplayed()
        composeRule.onNodeWithText("2. Allow restricted settings").assertIsDisplayed()
        composeRule.onNodeWithText("3. Set MySMSApp as default SMS").assertIsDisplayed()
        composeRule.onNodeWithTag(UnlockGuideTestTags.APP_INFO_DIAGRAM).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Go back").assertIsDisplayed()

        // Verify >= 48dp touch target heights (Constraint 5)
        val openBtnBounds = composeRule
            .onNodeWithTag(UnlockGuideTestTags.OPEN_APP_INFO_BUTTON)
            .getUnclippedBoundsInRoot()
        val retryBtnBounds = composeRule
            .onNodeWithTag(UnlockGuideTestTags.RETRY_ROLE_BUTTON)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Open App Info height (${openBtnBounds.height}) must be >= 48.dp",
            openBtnBounds.height >= 47.5.dp,
        )
        assertTrue(
            "Manual retry height (${retryBtnBounds.height}) must be >= 48.dp",
            retryBtnBounds.height >= 47.5.dp,
        )

        // Capture screenshot 1: Clean AppInfoUnlock screen matching Stitch reference
        saveDecorScreenshot("onboarding_step4_unlock_restricted_settings.png")

        // Expand OEM guide and switch to Xiaomi / POCO
        composeRule.onNodeWithTag(UnlockGuideTestTags.OEM_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Xiaomi / POCO")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(
            "MIUI 14 and HyperOS display a 10-second security confirmation dialog before unlocking.",
        ).performScrollTo().assertIsDisplayed()

        // Capture screenshot 2: OEM-expanded instructions
        saveDecorScreenshot("onboarding_step4_oem_xiaomi_guide.png")

        // Verify buttons fire actions
        composeRule.onNodeWithTag(UnlockGuideTestTags.OPEN_APP_INFO_BUTTON).performClick()
        composeRule.onNodeWithTag(UnlockGuideTestTags.RETRY_ROLE_BUTTON).performClick()
        assertTrue(openAppInfoClicks.get() == 1)
        assertTrue(retryClicks.get() == 1)

        // Verify LifecycleResumeEffect fires on ON_PAUSE -> ON_RESUME transition
        val beforeResume = resumeCount.get()
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        assertTrue(resumeCount.get() > beforeResume)

        // Capture screenshot 3: Explanation screen
        uiState = uiState.copy(step = OnboardingStep.EXPLANATION)
        composeRule.waitForIdle()
        saveDecorScreenshot("onboarding_step3_role_explanation.png")

        // Capture screenshot 4: Notifications screen after ROLE_SMS grant
        uiState = uiState.copy(
            step = OnboardingStep.NOTIFICATIONS,
            isSmsRoleHeld = true,
            requiresRuntimeNotificationPrompt = true,
        )
        composeRule.waitForIdle()
        saveDecorScreenshot("onboarding_step5_notifications.png")
    }

    @Test
    fun `Safe Preview onboarding gate replaces role-request prompt when isSmsRoleHeld is false`() {
        val defaultState = OnboardingUiState(
            step = OnboardingStep.EXPLANATION,
            installSource = InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 34,
                rawPackageSource = 4,
            ),
            isSmsRoleHeld = false,
        )
        val openDefaultAppsClicks = AtomicInteger(0)
        val continueSafePreviewClicks = AtomicInteger(0)
        val checkSettingsClicks = AtomicInteger(0)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState = defaultState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onOpenDefaultAppsClick = { openDefaultAppsClicks.incrementAndGet() },
                    onContinueInSafePreviewClick = { continueSafePreviewClicks.incrementAndGet() },
                    onCheckRoleStatusInSettingsClick = { checkSettingsClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        // Approved Stitch Safe Preview Gate copy and readiness cards
        composeRule.onNodeWithText("Safe Preview Mode").assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithText("Your current SMS app stays active").assertIsDisplayed()
        composeRule.onNodeWithText("Default SMS role disabled for data safety").assertIsDisplayed()
        composeRule.onNodeWithText("Zero silent message loss").assertIsDisplayed()
        composeRule.onNodeWithText("External share links preserved").assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.SAFETY_ALERT_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.READINESS_CARD_ZERO_LOSS).assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.READINESS_CARD_SHARE_LINKS).assertIsDisplayed()

        // Default-SMS request button MUST NOT exist in Safe Preview mode
        assertEquals(
            0,
            composeRule.onAllNodesWithTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON).fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Set MySMSApp as default SMS").fetchSemanticsNodes().size,
        )

        // Touch target >= 48dp checks
        val openDefaultAppsBounds = composeRule
            .onNodeWithTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON)
            .getUnclippedBoundsInRoot()
        val continueBounds = composeRule
            .onNodeWithTag(SafePreviewTestTags.CONTINUE_SAFE_PREVIEW_BUTTON)
            .getUnclippedBoundsInRoot()
        assertTrue(openDefaultAppsBounds.height >= 47.5.dp)
        assertTrue(continueBounds.height >= 47.5.dp)

        saveDecorScreenshot("safe_preview_onboarding_gate.png")

        composeRule.onNodeWithTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON).performClick()
        composeRule.onNodeWithTag(SafePreviewTestTags.CONTINUE_SAFE_PREVIEW_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag(SafePreviewTestTags.CHECK_ROLE_SETTINGS_BUTTON).performClick()

        assertEquals(1, openDefaultAppsClicks.get())
        assertEquals(1, continueSafePreviewClicks.get())
        assertEquals(1, checkSettingsClicks.get())
    }

    @Test
    fun `Upgraded legacy install holding ROLE_SMS displays blocking role-handoff gate in Onboarding`() {
        val heldRoleState = OnboardingUiState(
            step = OnboardingStep.EXPLANATION,
            installSource = InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 34,
                rawPackageSource = 4,
            ),
            isSmsRoleHeld = true,
        )
        val openDefaultAppsClicks = AtomicInteger(0)

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState = heldRoleState,
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    onOpenDefaultAppsClick = { openDefaultAppsClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SafePreviewTestTags.BLOCKING_ROLE_HANDOFF_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Switch back to your stock SMS app").assertIsDisplayed()
        composeRule.onNodeWithTag(SafePreviewTestTags.CONTINUE_SAFE_PREVIEW_BUTTON).assertIsNotEnabled()

        saveDecorScreenshot("blocking_role_handoff_onboarding.png")

        composeRule.onNodeWithTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON).performClick()
        assertEquals(1, openDefaultAppsClicks.get())
    }

    private fun saveDecorScreenshot(fileName: String) {
        val dirPath = System.getProperty("mysms.screenshotsDir") ?: "/tmp/screenshots"
        val outDir = File(dirPath)
        outDir.mkdirs()
        composeRule.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                FileOutputStream(File(outDir, fileName)).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }
}
