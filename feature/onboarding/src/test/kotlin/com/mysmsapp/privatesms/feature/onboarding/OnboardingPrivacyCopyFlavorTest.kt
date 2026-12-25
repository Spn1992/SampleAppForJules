package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OnboardingPrivacyCopyFlavorTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val standardInstallSource =
        InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

    @Test
    fun `step1_standardFlavorShowsOnDevicePrivacyAndOptionalDriveBackupCopy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.EXPLANATION, cloudBackupEnabled = true)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_standard_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_standard_body)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_offline_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_offline_body)).assertDoesNotExist()
        composeRule.onNodeWithText("zero cloud servers", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("zero network permissions", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("100% offline", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun `step1_offlineFlavorRetainsExactOfflineOnlyPromiseCopy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.EXPLANATION, cloudBackupEnabled = false)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_offline_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_offline_body)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_standard_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_standard_body)).assertDoesNotExist()
    }

    @Test
    fun `step4_standardFlavorShowsGoogleDriveEncryptedRestoreCard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.BACKUP_RESTORE, cloudBackupEnabled = true)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_backup_restore_gdrive_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_backup_restore_gdrive_body)).assertIsDisplayed()
    }

    @Test
    fun `step4_offlineFlavorHidesGoogleDriveEncryptedRestoreCard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.BACKUP_RESTORE, cloudBackupEnabled = false)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_backup_restore_gdrive_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_backup_restore_gdrive_body)).assertDoesNotExist()
    }

    @Test
    fun `step5_standardFlavorShowsOnDeviceQuickSetupCopyWithout100PercentOfflineClaim`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.QUICK_SETUP, cloudBackupEnabled = true)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_quick_setup_body_standard)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_quick_setup_body)).assertDoesNotExist()
        composeRule.onNodeWithText("100% offline", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun `step5_offlineFlavorRetainsExactOfflineQuickSetupCopy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        renderStep(step = OnboardingStep.QUICK_SETUP, cloudBackupEnabled = false)

        composeRule.onNodeWithText(context.getString(R.string.onboarding_quick_setup_body)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_quick_setup_body_standard)).assertDoesNotExist()
    }

    @Test
    fun `onboardingScreen_cloudBackupEnabledParamOverridesStateForStep1`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = OnboardingStep.EXPLANATION,
                            installSource = standardInstallSource,
                            cloudBackupEnabled = false,
                        ),
                    onRequestInitialSmsRoleClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onBackFromUnlockClick = {},
                    onPrimaryNotificationsClick = {},
                    onSkipNotificationsClick = {},
                    cloudBackupEnabled = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_standard_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.onboarding_promise_offline_title)).assertDoesNotExist()
    }

    private fun renderStep(
        step: OnboardingStep,
        cloudBackupEnabled: Boolean,
    ) {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            step = step,
                            installSource = standardInstallSource,
                            cloudBackupEnabled = cloudBackupEnabled,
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
    }
}
