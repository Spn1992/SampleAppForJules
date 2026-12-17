package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AccessibleStatusBannerTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun severityMapsToExpectedLiveRegionModes() {
        assertEquals(LiveRegionMode.Polite, AccessibleStatusBannerSeverity.Info.liveRegionMode)
        assertEquals(LiveRegionMode.Polite, AccessibleStatusBannerSeverity.Progress.liveRegionMode)
        assertEquals(LiveRegionMode.Polite, AccessibleStatusBannerSeverity.Warning.liveRegionMode)
        assertEquals(LiveRegionMode.Assertive, AccessibleStatusBannerSeverity.Error.liveRegionMode)
        assertEquals(LiveRegionMode.Assertive, AccessibleStatusBannerSeverity.SecurityAlert.liveRegionMode)
    }

    @Test
    fun rendersAllSeveritiesWithLiveRegionSemanticsAndMergedDescendants() {
        composeRule.setContent {
            AllBannerVariantsShowcase()
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("banner_info")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("banner_progress")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("banner_progress_indicator", useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("banner_warning")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("banner_trailing", useUnmergedTree = true)
            .assertIsDisplayed()

        val alertNode =
            composeRule
                .onNodeWithTag("banner_security_alert")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
                .fetchSemanticsNode()

        val mergedTexts = alertNode.config[SemanticsProperties.Text].map { it.text }
        assertTrue("Expected title merged in semantics", mergedTexts.contains("Possible phishing alert"))
        assertTrue(
            "Expected description merged in semantics",
            mergedTexts.contains("Promotional sender contains an OTP or banking request."),
        )

        val screenshotFile = File("/tmp/accessible_status_banner_variants.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Banner variants screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)
    }

    @Test
    fun errorSeverityWithActionsContentKeepsButtonsIndependentlyFocusable() {
        var retryClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AccessibleStatusBanner(
                    title = "Message failed to send",
                    message = "Check your SIM connection and retry.",
                    severity = AccessibleStatusBannerSeverity.Error,
                    leadingIcon = Icons.Outlined.WarningAmber,
                    actionsContent = {
                        Button(
                            onClick = { retryClicks += 1 },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("banner_retry_btn"),
                        ) {
                            Text("Retry")
                        }
                        OutlinedButton(
                            onClick = { dismissClicks += 1 },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("banner_dismiss_btn"),
                        ) {
                            Text("Dismiss")
                        }
                    },
                    modifier = Modifier.testTag("banner_error"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("banner_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule
            .onNodeWithTag("banner_retry_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule
            .onNodeWithTag("banner_dismiss_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)
    }

    @androidx.compose.runtime.Composable
    private fun AllBannerVariantsShowcase() {
        MySmsTheme(darkTheme = false) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AccessibleStatusBanner(
                    message = "Backup completed cleanly.",
                    severity = AccessibleStatusBannerSeverity.Info,
                    modifier = Modifier.testTag("banner_info"),
                )
                AccessibleStatusBanner(
                    message = "Sorting inbox on-device · 50+ SMS & MMS scanned",
                    severity = AccessibleStatusBannerSeverity.Progress,
                    leadingIcon = Icons.Filled.VerifiedUser,
                    progressContent = {
                        LinearProgressIndicator(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("banner_progress_indicator"),
                        )
                    },
                    modifier = Modifier.testTag("banner_progress"),
                )
                AccessibleStatusBanner(
                    message = "Default SMS access is required before sending.",
                    severity = AccessibleStatusBannerSeverity.Warning,
                    trailingContent = {
                        Text(
                            text = "Action",
                            modifier = Modifier.testTag("banner_trailing"),
                        )
                    },
                    modifier = Modifier.testTag("banner_warning"),
                )
                AccessibleStatusBanner(
                    title = "Possible phishing alert",
                    message = "Promotional sender contains an OTP or banking request.",
                    severity = AccessibleStatusBannerSeverity.SecurityAlert,
                    leadingIcon = Icons.Outlined.WarningAmber,
                    leadingIconContentDescription = "Phishing warning",
                    modifier = Modifier.testTag("banner_security_alert"),
                )
            }
        }
    }

    private fun saveRootScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
