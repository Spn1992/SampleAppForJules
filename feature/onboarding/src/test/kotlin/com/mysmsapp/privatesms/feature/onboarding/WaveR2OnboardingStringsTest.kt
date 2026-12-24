package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun onboardingStatusResources_resolveWithContextAndFormatArgs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = AppBrandConfig.DEFAULT_APP_NAME

        assertEquals(
            "Opening Android default SMS prompt.",
            OnboardingUiText.Resource(R.string.onboarding_status_opening_sms_prompt).resolve(context),
        )
        assertEquals(
            "Restricted settings are still blocked. Open App Info, enable Allow restricted settings from the menu, then return here.",
            OnboardingUiText.Resource(R.string.onboarding_status_restricted_still_blocked).resolve(context),
        )
        assertEquals(
            "Android blocked the first prompt. Follow the steps below to unlock restricted settings in App Info.",
            OnboardingUiText.Resource(R.string.onboarding_status_first_prompt_blocked).resolve(context),
        )
        assertEquals(
            "$appName must be set as your default SMS app to organize messages offline. Tap below to try again.",
            OnboardingUiText.Resource(R.string.onboarding_status_default_sms_required, listOf(appName)).resolve(context),
        )
        assertEquals(
            "Opening App Info for $appName. Enable Allow restricted settings, then come back.",
            OnboardingUiText.Resource(R.string.onboarding_status_opening_app_info, listOf(appName)).resolve(context),
        )
        val openFailed =
            OnboardingUiText
                .Resource(R.string.onboarding_status_open_app_info_failed, listOf(appName))
                .resolve(context)
        assertTrue(openFailed.contains("Settings > Apps > $appName"))
        assertTrue(openFailed.contains("Allow restricted settings"))
        assertTrue(openFailed.contains("'I enabled it, try again'"))
        assertEquals(
            "Welcome back. Confirm $appName as your default SMS app.",
            OnboardingUiText.Resource(R.string.onboarding_status_welcome_back_confirm, listOf(appName)).resolve(context),
        )
        assertEquals(
            "Checking default SMS permission.",
            OnboardingUiText.Resource(R.string.onboarding_status_checking_sms_permission).resolve(context),
        )
        assertEquals(
            "Optional: allow contacts to see saved names instead of numbers.",
            OnboardingUiText.Resource(R.string.onboarding_status_optional_contacts).resolve(context),
        )
        assertEquals(
            "Optional: restore an encrypted backup or import SMS history.",
            OnboardingUiText.Resource(R.string.onboarding_status_optional_restore).resolve(context),
        )
        assertEquals(
            "Default SMS access granted.",
            OnboardingUiText.Resource(R.string.onboarding_status_sms_access_granted).resolve(context),
        )
        assertEquals(
            "Setup complete. Organizing your inbox offline.",
            OnboardingUiText.Resource(R.string.onboarding_status_setup_complete).resolve(context),
        )
    }

    @Test
    fun onboardingBackupRestoreResources_usePlainCopyAndFormatAppName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val customAppName = "VaultSMS"

        assertEquals(
            "Encrypted app backups",
            OnboardingUiText.Resource(R.string.onboarding_backup_restore_psmsbak_title).resolve(context),
        )
        assertEquals(
            "Restore a password-protected backup created by $customAppName, including messages, vault items, and reminders.",
            OnboardingUiText
                .Resource(R.string.onboarding_backup_restore_psmsbak_body, listOf(customAppName))
                .resolve(context),
        )
        assertEquals(
            "SMS Backup & Restore imports",
            OnboardingUiText.Resource(R.string.onboarding_backup_restore_xml_title).resolve(context),
        )
        assertEquals(
            "Import standard SMS Backup & Restore files locally on your device without uploading anything.",
            OnboardingUiText.Resource(R.string.onboarding_backup_restore_xml_body).resolve(context),
        )
    }

    @Test
    fun onboardingStepLabels_resolveThroughStringResources() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guardedSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 4)
        val standardSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)

        assertEquals(
            "Step 1 of 6",
            OnboardingUiState(step = OnboardingStep.EXPLANATION, installSource = guardedSource).stepLabel.resolve(context),
        )
        assertEquals(
            "Step 2 of 5",
            OnboardingUiState(step = OnboardingStep.NOTIFICATIONS, installSource = standardSource).stepLabel.resolve(context),
        )
        assertEquals(
            "Step 2 of 4",
            OnboardingUiState(
                step = OnboardingStep.NOTIFICATIONS,
                installSource = standardSource,
                includesContactsStep = false,
            ).stepLabel.resolve(context),
        )
        assertEquals(
            "Step 3 of 5 · Optional",
            OnboardingUiState(step = OnboardingStep.CONTACTS, installSource = standardSource).stepLabel.resolve(context),
        )
        assertEquals(
            "Step 4 of 5 · Optional",
            OnboardingUiState(step = OnboardingStep.BACKUP_RESTORE, installSource = standardSource).stepLabel.resolve(context),
        )
        assertEquals(
            "Step 5 of 5 · Optional",
            OnboardingUiState(step = OnboardingStep.QUICK_SETUP, installSource = standardSource).stepLabel.resolve(context),
        )
    }

    @Test
    fun onboardingExplanationScreen_rendersResourceBackedStatusAnnouncement() {
        val standardSource = InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 2)
        val appName = AppBrandConfig.DEFAULT_APP_NAME

        composeRule.setContent {
            MySmsTheme {
                OnboardingScreen(
                    uiState =
                        OnboardingUiState(
                            appName = appName,
                            step = OnboardingStep.EXPLANATION,
                            installSource = standardSource,
                            statusAnnouncement =
                                OnboardingUiText.Resource(
                                    R.string.onboarding_status_default_sms_required,
                                    listOf(appName),
                                ),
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

        composeRule.onNodeWithTag(OnboardingTestTags.EXPLANATION_STATUS).assertIsDisplayed()
        composeRule
            .onNodeWithText("$appName must be set as your default SMS app to organize messages offline. Tap below to try again.")
            .assertIsDisplayed()
    }
}
