package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk4OnboardingTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun onboardingScreen_rendersLocalizedStepLabelsForStandardStep() {
        val standardInstall = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)
        composeRule.setContent {
            MySmsTheme {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.EXPLANATION,
                            installSource = standardInstall,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }

        composeRule.onNodeWithText("Step 1 of 4").assertIsDisplayed()
    }

    @Test
    fun onboardingScreen_rendersLocalizedOptionalContactsStepLabel() {
        val standardInstall = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)
        composeRule.setContent {
            MySmsTheme {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.CONTACTS,
                            installSource = standardInstall,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                )
            }
        }

        composeRule.onNodeWithText("Step 3 of 4 · Optional").assertIsDisplayed()
    }
}
