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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveR2OnboardingStringsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun onboardingContactsAndNotificationsSteps_renderExternalizedStrings() {
        val baseSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        composeRule.setContent {
            MySmsTheme {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.CONTACTS,
                            installSource = baseSource,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithText("See names instead of numbers").assertIsDisplayed()
        composeRule.onNodeWithText("Allow contacts").assertIsDisplayed()
        composeRule.onNodeWithText("Skip for now").assertIsDisplayed()
    }
}
