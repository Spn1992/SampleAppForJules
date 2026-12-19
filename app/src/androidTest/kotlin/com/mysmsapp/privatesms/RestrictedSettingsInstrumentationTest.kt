package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.feature.onboarding.OnboardingTestTags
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

            // Wait for any external system RoleManager / Restricted setting dialog and dismiss it reliably
            dismissExternalRoleDialog(device = device, appPackage = context.packageName)
            waitForMainActivityResumed(device = device, appPackage = context.packageName)

            // Step 2: App transitions to guided AppInfoUnlock checklist
            composeRule.waitForIdle()
            waitForTextDisplayed("Unlock default SMS access")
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
            waitForTextDisplayed("Instant OTP & personal alerts")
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

    private fun dismissExternalRoleDialog(
        device: UiDevice,
        appPackage: String,
    ) {
        // Poll foreground package directly so system UI bars do not trigger premature dismissal.
        waitUntilCondition(timeoutMs = EXTERNAL_WINDOW_WAIT_TIMEOUT_MS) {
            val foregroundPkg = device.currentPackageName
            !foregroundPkg.isNullOrEmpty() && foregroundPkg != appPackage
        }

        repeat(MAX_DISMISS_ATTEMPTS) {
            device.waitForIdle()
            val foregroundPkg = device.currentPackageName
            if (foregroundPkg == appPackage) {
                return
            }
            if (!foregroundPkg.isNullOrEmpty()) {
                device.pressBack()
            }
            val returnedToApp = device.wait(Until.hasObject(By.pkg(appPackage)), RETURN_TO_APP_WAIT_TIMEOUT_MS)
            if (returnedToApp && device.currentPackageName == appPackage) {
                return
            }
        }
    }

    private fun waitForMainActivityResumed(
        device: UiDevice,
        appPackage: String,
    ) {
        device.waitForIdle()
        val resumed =
            waitUntilCondition(timeoutMs = RESUME_WAIT_TIMEOUT_MS) {
                device.currentPackageName == appPackage &&
                    composeRule.activityRule.scenario.state == Lifecycle.State.RESUMED
            }
        val currentPackage = device.currentPackageName
        val lifecycleState = composeRule.activityRule.scenario.state
        assertTrue(
            "Expected MainActivity to resume in foreground ($appPackage, RESUMED) after dismissing role dialog, " +
                "but foregroundPackage=$currentPackage, lifecycleState=$lifecycleState",
            resumed && currentPackage == appPackage && lifecycleState == Lifecycle.State.RESUMED,
        )
    }

    private fun waitForTextDisplayed(text: String) {
        composeRule.waitUntil(timeoutMillis = COMPOSE_NODE_WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text).assertIsDisplayed()
    }

    private fun waitUntilCondition(
        timeoutMs: Long,
        pollIntervalMs: Long = POLL_INTERVAL_MS,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) {
                return true
            }
            SystemClock.sleep(pollIntervalMs)
        }
        return condition()
    }

    private companion object {
        const val EXTERNAL_WINDOW_WAIT_TIMEOUT_MS = 5_000L
        const val RETURN_TO_APP_WAIT_TIMEOUT_MS = 5_000L
        const val RESUME_WAIT_TIMEOUT_MS = 10_000L
        const val COMPOSE_NODE_WAIT_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 100L
        const val MAX_DISMISS_ATTEMPTS = 3
    }
}
