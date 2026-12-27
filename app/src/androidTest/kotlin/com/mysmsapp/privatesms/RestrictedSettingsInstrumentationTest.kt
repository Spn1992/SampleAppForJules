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
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.feature.onboarding.OnboardingTestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.regex.Pattern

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
            dismissSystemAnrDialogIfPresent(device = device, appPackage = context.packageName)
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
            dismissSystemAnrDialogIfPresent(device = device, appPackage = context.packageName)
            composeRule.onNodeWithTag(OnboardingTestTags.REQUEST_SMS_ROLE_BUTTON).assertIsDisplayed()
        }
    }

    private fun dismissExternalRoleDialog(
        device: UiDevice,
        appPackage: String,
    ) {
        // Poll foreground package directly so system UI bars do not trigger premature dismissal.
        val externalWindowAppeared =
            waitUntilCondition(timeoutMs = EXTERNAL_WINDOW_WAIT_TIMEOUT_MS) {
                val foregroundPkg = device.currentPackageName
                !foregroundPkg.isNullOrEmpty() && foregroundPkg != appPackage
            }
        if (!externalWindowAppeared) {
            return
        }

        // Wait for dialog content and a clickable dismissal button before interacting so we do not race presentation.
        waitUntilCondition(timeoutMs = DIALOG_CONTROL_WAIT_TIMEOUT_MS) {
            device.currentPackageName == appPackage || findDismissButton(device, appPackage) != null
        }

        repeat(MAX_DISMISS_ATTEMPTS) {
            device.waitForIdle()
            val foregroundPkg = device.currentPackageName
            if (foregroundPkg == appPackage) {
                return
            }

            val clickedDismissControl = clickDismissButtonIfPresent(device, appPackage)
            if (clickedDismissControl && waitForAppForeground(device, appPackage)) {
                return
            }

            if (device.currentPackageName == appPackage) {
                return
            }

            if (!device.currentPackageName.isNullOrEmpty()) {
                device.pressBack()
            }
            if (waitForAppForeground(device, appPackage)) {
                return
            }
        }
    }

    private fun clickDismissButtonIfPresent(
        device: UiDevice,
        appPackage: String,
    ): Boolean =
        try {
            val dismissButton = findDismissButton(device, appPackage)
            if (dismissButton != null) {
                dismissButton.click()
                true
            } else {
                false
            }
        } catch (_: StaleObjectException) {
            false
        }

    private fun dismissSystemAnrDialogIfPresent(
        device: UiDevice,
        appPackage: String,
    ): Boolean {
        if (device.currentPackageName != ANDROID_SYSTEM_PACKAGE) {
            return false
        }
        if (isAppUnderTestAnrDialog(device, appPackage)) {
            return false
        }
        val anrDismissButton =
            findSafeDialogButtonById(device, ANDROID_ANR_CLOSE_ID, appPackage)
                ?: findClickableControl(device, By.text(ANR_CLOSE_APP_LABEL_PATTERN), appPackage)
                ?: findClickableControl(device, By.desc(ANR_CLOSE_APP_LABEL_PATTERN), appPackage)
                ?: findSafeDialogButtonById(device, ANDROID_ANR_WAIT_ID, appPackage)
                ?: return false
        return try {
            anrDismissButton.click()
            device.waitForIdle()
            true
        } catch (_: StaleObjectException) {
            false
        }
    }

    private fun isAppUnderTestAnrDialog(
        device: UiDevice,
        appPackage: String,
    ): Boolean {
        if (device.currentPackageName != ANDROID_SYSTEM_PACKAGE) {
            return false
        }
        return try {
            device
                .findObjects(By.res(ANDROID_ALERT_TITLE_ID))
                .asSequence()
                .filter { obj ->
                    val pkg = obj.applicationPackage
                    pkg.isNullOrEmpty() || pkg == ANDROID_SYSTEM_PACKAGE
                }.mapNotNull { it.text?.trim() }
                .any { title ->
                    title.contains(appPackage, ignoreCase = true) ||
                        title.contains(APP_NAME_MARKER, ignoreCase = true)
                }
        } catch (_: StaleObjectException) {
            true
        }
    }

    private fun findDismissButton(
        device: UiDevice,
        appPackage: String,
    ): UiObject2? {
        if (isAppUnderTestAnrDialog(device, appPackage)) {
            return null
        }

        findClickableControl(device, By.text(DISMISS_LABEL_PATTERN), appPackage)?.let { return it }
        findClickableControl(device, By.desc(DISMISS_LABEL_PATTERN), appPackage)?.let { return it }

        findSafeDialogButtonById(device, ANDROID_ANR_CLOSE_ID, appPackage)?.let { return it }
        findSafeDialogButtonById(device, ANDROID_ANR_WAIT_ID, appPackage)?.let { return it }

        val negativeButton = findSafeDialogButtonById(device, ANDROID_BUTTON_NEGATIVE_ID, appPackage)
        if (negativeButton != null) {
            return negativeButton
        }

        findSafeDialogButtonById(device, ANDROID_BUTTON_NEUTRAL_ID, appPackage)?.let { return it }

        // Only consider button1 when no negative button exists (e.g., single-button ECM notice),
        // and never click positive role-grant actions such as "Set as default".
        val hasNegativeButton = findClickableControl(device, By.res(ANDROID_BUTTON_NEGATIVE_ID), appPackage) != null
        if (!hasNegativeButton) {
            findSafeDialogButtonById(device, ANDROID_BUTTON_POSITIVE_ID, appPackage)?.let { return it }
        }
        return null
    }

    private fun findSafeDialogButtonById(
        device: UiDevice,
        resourceId: String,
        appPackage: String,
    ): UiObject2? {
        val button = findClickableControl(device, By.res(resourceId), appPackage) ?: return null
        return try {
            val label = button.text?.trim().orEmpty()
            val description = button.contentDescription?.trim().orEmpty()
            val isUnsafeAction =
                NON_DISMISS_ACTION_PATTERN.matcher(label).find() ||
                    NON_DISMISS_ACTION_PATTERN.matcher(description).find()
            if (isUnsafeAction) null else button
        } catch (_: StaleObjectException) {
            null
        }
    }

    private fun findClickableControl(
        device: UiDevice,
        selector: BySelector,
        appPackage: String,
    ): UiObject2? =
        try {
            device
                .findObjects(selector)
                .asSequence()
                .filter { obj ->
                    val pkg = obj.applicationPackage
                    pkg.isNullOrEmpty() || pkg != appPackage
                }.mapNotNull { obj ->
                    when {
                        obj.isClickable && obj.isEnabled -> obj
                        else -> obj.parent?.takeIf { it.isClickable && it.isEnabled }
                    }
                }.firstOrNull()
        } catch (_: StaleObjectException) {
            null
        }

    private fun waitForAppForeground(
        device: UiDevice,
        appPackage: String,
    ): Boolean =
        waitUntilCondition(timeoutMs = RETURN_TO_APP_WAIT_TIMEOUT_MS) {
            device.currentPackageName == appPackage
        }

    private fun waitForMainActivityResumed(
        device: UiDevice,
        appPackage: String,
    ) {
        device.waitForIdle()
        val resumed =
            waitUntilCondition(timeoutMs = RESUME_WAIT_TIMEOUT_MS) {
                val inForeground = device.currentPackageName == appPackage
                val isResumed = composeRule.activityRule.scenario.state == Lifecycle.State.RESUMED
                if (inForeground && isResumed) {
                    true
                } else {
                    dismissSystemAnrDialogIfPresent(device = device, appPackage = appPackage)
                    device.currentPackageName == appPackage &&
                        composeRule.activityRule.scenario.state == Lifecycle.State.RESUMED
                }
            }
        val currentPackage = device.currentPackageName
        val lifecycleState = composeRule.activityRule.scenario.state
        if (!(resumed && currentPackage == appPackage && lifecycleState == Lifecycle.State.RESUMED)) {
            val hierarchySummary = captureWindowHierarchySummary(device)
            fail(
                "Expected MainActivity to resume in foreground ($appPackage, RESUMED) after dismissing role dialog, " +
                    "but foregroundPackage=$currentPackage, lifecycleState=$lifecycleState, " +
                    "windowHierarchy=$hierarchySummary",
            )
        }
    }

    private fun captureWindowHierarchySummary(device: UiDevice): String =
        try {
            val output = ByteArrayOutputStream()
            device.dumpWindowHierarchy(output)
            summarizeWindowHierarchy(String(output.toByteArray(), Charsets.UTF_8))
        } catch (e: IOException) {
            "<dumpWindowHierarchy failed: ${e.message ?: e::class.java.simpleName}>"
        } catch (e: IllegalStateException) {
            "<dumpWindowHierarchy failed: ${e.message ?: e::class.java.simpleName}>"
        }

    private fun summarizeWindowHierarchy(rawXml: String): String {
        val builder = StringBuilder()
        var truncated = false
        for (match in XML_NODE_REGEX.findAll(rawXml)) {
            val formattedNode = formatNodeSummary(match.groupValues[1]) ?: continue
            val separator = if (builder.isEmpty()) "" else " | "
            if (builder.length + separator.length + formattedNode.length > MAX_HIERARCHY_SUMMARY_CHARS) {
                truncated = true
                break
            }
            builder.append(separator).append(formattedNode)
        }
        if (builder.isNotEmpty()) {
            return if (truncated) "$builder..." else builder.toString()
        }
        val collapsed = rawXml.replace(WHITESPACE_REGEX, " ").trim()
        return if (collapsed.length <= MAX_HIERARCHY_SUMMARY_CHARS) {
            collapsed.ifEmpty { "<empty>" }
        } else {
            collapsed.take(MAX_HIERARCHY_SUMMARY_CHARS) + "..."
        }
    }

    private fun formatNodeSummary(attributes: String): String? {
        val values = mutableMapOf<String, String>()
        for (attr in XML_ATTR_REGEX.findAll(attributes)) {
            values[attr.groupValues[1]] = attr.groupValues[2]
        }
        val text = values["text"].orEmpty()
        val desc = values["content-desc"].orEmpty()
        val resId = values["resource-id"].orEmpty()
        val clickable = values["clickable"] == "true"
        val hasSummaryFields = text.isNotEmpty() || desc.isNotEmpty() || resId.isNotEmpty()
        if (!hasSummaryFields && !clickable) {
            return null
        }
        val parts = mutableListOf<String>()
        values["package"]?.takeIf { it.isNotEmpty() }?.let { parts += "pkg=$it" }
        values["class"]?.takeIf { it.isNotEmpty() }?.let { parts += "cls=${it.substringAfterLast('.')}" }
        if (resId.isNotEmpty()) parts += "id=$resId"
        if (text.isNotEmpty()) parts += "text=\"$text\""
        if (desc.isNotEmpty()) parts += "desc=\"$desc\""
        if (clickable) parts += "clickable=true"
        return "[${parts.joinToString(" ")}]"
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
        const val DIALOG_CONTROL_WAIT_TIMEOUT_MS = 3_000L
        const val RETURN_TO_APP_WAIT_TIMEOUT_MS = 5_000L
        const val RESUME_WAIT_TIMEOUT_MS = 10_000L
        const val COMPOSE_NODE_WAIT_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 100L
        const val MAX_DISMISS_ATTEMPTS = 3
        const val MAX_HIERARCHY_SUMMARY_CHARS = 2_000

        const val ANDROID_SYSTEM_PACKAGE = "android"
        const val ANDROID_ALERT_TITLE_ID = "android:id/alertTitle"
        const val ANDROID_ANR_CLOSE_ID = "android:id/aerr_close"
        const val ANDROID_ANR_WAIT_ID = "android:id/aerr_wait"
        const val APP_NAME_MARKER = "MySMSApp"

        const val ANDROID_BUTTON_POSITIVE_ID = "android:id/button1"
        const val ANDROID_BUTTON_NEGATIVE_ID = "android:id/button2"
        const val ANDROID_BUTTON_NEUTRAL_ID = "android:id/button3"

        val ANR_CLOSE_APP_LABEL_PATTERN: Pattern =
            Pattern.compile("^close app$", Pattern.CASE_INSENSITIVE)
        val DISMISS_LABEL_PATTERN: Pattern =
            Pattern.compile("^(ok|close|close app|cancel|got it|dismiss)$", Pattern.CASE_INSENSITIVE)
        val NON_DISMISS_ACTION_PATTERN: Pattern =
            Pattern.compile("(set as default|allow|learn more|settings|open|continue|grant)", Pattern.CASE_INSENSITIVE)
        val XML_NODE_REGEX = Regex("<node\\b([^>]+)>")
        val XML_ATTR_REGEX = Regex("(package|class|resource-id|text|content-desc|clickable)=\"([^\"]*)\"")
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
