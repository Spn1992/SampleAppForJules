package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OnboardingComposeUiAndScreenshotTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `AppInfoUnlock screen matches Stitch layout, enforces 48dp touch targets, switches OEM skins, and captures screenshots`() {
        var uiState by mutableStateOf(
            OnboardingUiState(
                step = OnboardingStep.APP_INFO_UNLOCK,
                installSource =
                    InstallSourceClassification.fromApi33InstallSource(
                        sdkInt = 34,
                        rawPackageSource = 4,
                    ),
                selectedOemSkin = OemSkin.PIXEL,
                isOemGuideExpanded = false,
                hasTriggeredInitialRolePrompt = true,
            ),
        )
        val openAppInfoClicks = AtomicInteger(0)
        val retryClicks = AtomicInteger(0)
        val resumeCount = AtomicInteger(0)
        val backFromContactsClicks = AtomicInteger(0)
        val backFromBackupClicks = AtomicInteger(0)
        val skipToInboxClicks = AtomicInteger(0)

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
                    onBackFromContactsClick = { backFromContactsClicks.incrementAndGet() },
                    onBackFromBackupRestoreClick = { backFromBackupClicks.incrementAndGet() },
                    onSkipToInboxClick = { skipToInboxClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        // Verify Stitch design elements & copy
        composeRule.onNodeWithText("Step 2 of 6").assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock default SMS access").assertIsDisplayed()
        composeRule.onNodeWithText("Triggered SMS role prompt").assertIsDisplayed()
        composeRule.onAllNodesWithText("Allow restricted settings").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Set MySMSApp as default SMS").assertIsDisplayed()
        composeRule.onNodeWithText("1. Triggered SMS role prompt").assertDoesNotExist()
        composeRule.onNodeWithText("2. Allow restricted settings").assertDoesNotExist()
        composeRule.onNodeWithText("3. Set MySMSApp as default SMS").assertDoesNotExist()
        composeRule.onNodeWithTag(UnlockGuideTestTags.APP_INFO_DIAGRAM).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Go back").assertIsDisplayed()

        // Verify >= 48dp touch target heights (Constraint 5)
        val openBtnBounds =
            composeRule
                .onNodeWithTag(UnlockGuideTestTags.OPEN_APP_INFO_BUTTON)
                .getUnclippedBoundsInRoot()
        val retryBtnBounds =
            composeRule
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
        composeRule
            .onNodeWithTag(UnlockGuideTestTags.OEM_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Xiaomi / POCO")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(
                "MIUI 14 and HyperOS display a 10-second security confirmation dialog before unlocking.",
            ).performScrollTo()
            .assertIsDisplayed()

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
        composeRule.onNodeWithText("Step 1 of 6").assertIsDisplayed()
        composeRule.onNodeWithText("Extra unlock step needed (Android 14)").assertIsDisplayed()
        composeRule.onNodeWithText("Sideloaded APK detected (Android 34)").assertDoesNotExist()
        saveDecorScreenshot("onboarding_step1_role_explanation.png")

        // Capture screenshot 4: Notifications screen after ROLE_SMS grant
        uiState =
            uiState.copy(
                step = OnboardingStep.NOTIFICATIONS,
                isSmsRoleHeld = true,
                requiresRuntimeNotificationPrompt = true,
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Step 3 of 6").assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON).assertIsDisplayed()
        saveDecorScreenshot("onboarding_step3_notifications.png")

        // Capture screenshot 5: Optional Contacts screen with back navigation and fast exit
        uiState = uiState.copy(step = OnboardingStep.CONTACTS)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Step 4 of 6 · Optional").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Go back").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON).assertIsDisplayed().performClick()
        assertTrue(backFromContactsClicks.get() == 1)
        assertTrue(skipToInboxClicks.get() == 1)
        saveDecorScreenshot("onboarding_step4_contacts.png")

        // Capture screenshot 6: Optional Backup/Restore screen with back navigation and fast exit
        uiState = uiState.copy(step = OnboardingStep.BACKUP_RESTORE)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Step 5 of 6 · Optional").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Go back").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Skip for now").assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.SKIP_TO_INBOX_BUTTON).assertIsDisplayed()
        assertTrue(backFromBackupClicks.get() == 1)
        saveDecorScreenshot("onboarding_step5_backup_restore.png")

        // Capture screenshot 7: Optional Quick Setup screen
        uiState = uiState.copy(step = OnboardingStep.QUICK_SETUP)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Step 6 of 6 · Optional").assertIsDisplayed()
        composeRule.onNodeWithText("Quick setup").assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_FINISH_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingTestTags.QUICK_SETUP_SKIP_BUTTON).assertIsDisplayed()
        saveDecorScreenshot("onboarding_step6_quick_setup.png")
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
