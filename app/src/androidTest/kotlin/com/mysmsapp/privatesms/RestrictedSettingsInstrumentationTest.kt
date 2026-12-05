package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.feature.onboarding.OnboardingTestTags
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation verification invoked by `scripts/ci/verify_restricted_onboarding.sh`
 * across both:
 * 1. Default developer install (`adb install`, `-e installMode default_adb`)
 * 2. Sideload restricted-settings install (`adb install --package-source 4`, `-e installMode sideload_restricted`)
 */
@RunWith(AndroidJUnit4::class)
class RestrictedSettingsInstrumentationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun verifyInstallSourceAndGuidedOnboardingFlow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val args = InstrumentationRegistry.getArguments()
        val installMode = args.getString("installMode", "default_adb")
        val packageSourceFlagSupported = args.getString("packageSourceFlagSupported", "true").toBoolean()
        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

        if (
            installMode == "sideload_restricted" &&
            packageSourceFlagSupported &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            assertEquals(
                "Expected adb install --package-source 4 to set PACKAGE_SOURCE_DOWNLOADED_FILE",
                PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE,
                classification.rawPackageSource,
            )
            assertTrue(classification.isRestrictedSettingsGuarded)

            // Step 1: Explanation screen is displayed first
            composeRule.onNodeWithTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON).performClick()

            // Wait for the external system RoleManager / Restricted setting dialog window before dismissing
            val externalPkgPattern = Pattern.compile("^(?!${Pattern.quote(context.packageName)}$).+")
            device.wait(Until.hasObject(By.pkg(externalPkgPattern)), 5_000L)
            device.waitForIdle()
            if (device.currentPackageName != context.packageName) {
                device.pressBack()
                device.wait(Until.hasObject(By.pkg(context.packageName)), 5_000L)
            }
            device.waitForIdle()

            // Step 2: App transitions to guided AppInfoUnlock checklist
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Unlock default SMS access").assertIsDisplayed()
            composeRule.onNodeWithTag(UnlockGuideTestTags.OPEN_APP_INFO_BUTTON).assertIsDisplayed()

            // Simulate user unlocking restricted settings and granting ROLE_SMS in system settings
            device.executeShellCommand(
                "appops set ${context.packageName} ACCESS_RESTRICTED_SETTINGS allow",
            )
            device.executeShellCommand(
                "cmd role add-role-holder android.app.role.SMS ${context.packageName}",
            )

            // Trigger manual/resume recheck and verify progression to Notifications -> Inbox
            composeRule.onNodeWithTag(UnlockGuideTestTags.RETRY_ROLE_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Instant OTP & personal alerts").assertIsDisplayed()
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertFalse(
                    "Default adb install should not report a guarded sideload package source",
                    classification.isRestrictedSettingsGuarded,
                )
            }
            composeRule.onNodeWithTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON).assertIsDisplayed()
        }
    }
}
