package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
                    statusTextTestTag = "banner_error_status",
                    modifier = Modifier.testTag("banner_error"),
                )
            }
        }
        composeRule.waitForIdle()

        assertTagHasNoLiveRegion("banner_error", "Outer banner Surface must not carry LiveRegion when actionsContent is present")

        val statusBodyNode =
            composeRule
                .onNodeWithTag("banner_error_status")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
                .fetchSemanticsNode()
        val statusTexts = statusBodyNode.config[SemanticsProperties.Text].map { it.text }
        assertTrue("Expected title merged in status body", statusTexts.contains("Message failed to send"))
        assertTrue(
            "Expected message merged in status body",
            statusTexts.contains("Check your SIM connection and retry."),
        )

        assertActionButtonOutsideLiveRegionAndClick("banner_retry_btn")
        assertActionButtonOutsideLiveRegionAndClick("banner_dismiss_btn")

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun interactiveTrailingContentScopesLiveRegionToStatusTextOnly() {
        var trailingClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AccessibleStatusBanner(
                    message = "Default SMS access is required to send messages.",
                    severity = AccessibleStatusBannerSeverity.Warning,
                    hasInteractiveTrailingContent = true,
                    statusTextTestTag = "banner_trailing_status",
                    trailingContent = {
                        Button(
                            onClick = { trailingClicks += 1 },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("banner_trailing_btn"),
                        ) {
                            Text("Enable")
                        }
                    },
                    modifier = Modifier.testTag("banner_interactive_trailing"),
                )
            }
        }
        composeRule.waitForIdle()

        val outerNode =
            composeRule
                .onNodeWithTag("banner_interactive_trailing")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Outer Surface must not carry LiveRegion when hasInteractiveTrailingContent is true",
            outerNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )

        composeRule
            .onNodeWithTag("banner_trailing_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val trailingBtnNode =
            composeRule
                .onNodeWithTag("banner_trailing_btn")
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertNull(
            "Interactive trailing button must not carry LiveRegion",
            trailingBtnNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        composeRule.onNodeWithTag("banner_trailing_btn").performClick()
        assertEquals(1, trailingClicks)
    }

    @Test
    fun trailingContentIsolatesLiveRegionByDefaultWithoutExplicitFlag() {
        var trailingClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AccessibleStatusBanner(
                    message = "Sync paused until you reconnect.",
                    severity = AccessibleStatusBannerSeverity.Warning,
                    statusTextTestTag = "default_safe_status",
                    trailingContent = {
                        Button(
                            onClick = { trailingClicks += 1 },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("default_safe_trailing_btn"),
                        ) {
                            Text("Reconnect")
                        }
                    },
                    modifier = Modifier.testTag("default_safe_banner"),
                )
            }
        }
        composeRule.waitForIdle()

        assertTagHasNoLiveRegion(
            "default_safe_banner",
            "Outer Surface must not carry LiveRegion by default when trailingContent is provided",
        )
        composeRule
            .onNodeWithTag("default_safe_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertActionButtonOutsideLiveRegionAndClick("default_safe_trailing_btn")
        assertEquals(1, trailingClicks)
    }

    @Test
    fun pinIntrusionAlertBanner_keepsDismissAndReviewButtonsOutsideLiveRegion() {
        var dismissClicks = 0
        var reviewClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PinIntrusionAlertBanner(
                    unacknowledgedCount = 2,
                    onDismiss = { dismissClicks += 1 },
                    onReviewLog = { reviewClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        assertTagHasNoLiveRegion(
            PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER,
            "Outer PinIntrusionAlertBanner Surface must not carry LiveRegion",
        )
        composeRule
            .onNodeWithText("Failed PIN attempts detected", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        assertActionButtonOutsideLiveRegionAndClick(
            PinIntrusionAuditTestTags.DEFAULT_ALERT_DISMISS_BUTTON,
            requireMinWidth = true,
        )
        assertActionButtonOutsideLiveRegionAndClick(PinIntrusionAuditTestTags.DEFAULT_ALERT_REVIEW_LOG_BUTTON)
        assertEquals(1, dismissClicks)
        assertEquals(1, reviewClicks)
    }

    @Test
    fun retryDismissErrorBanner_enforcesAssertiveSemanticsTouchTargetsCanRetryAndCallbacks() {
        var canRetry by mutableStateOf(true)
        var retryClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                RetryDismissErrorBanner(
                    message = "Unable to complete action right now.",
                    canRetry = canRetry,
                    onRetry = { retryClicks += 1 },
                    onDismiss = { dismissClicks += 1 },
                    retryLabel = "Go",
                    dismissLabel = "OK",
                    bannerTestTag = "shared_error_banner",
                    retryButtonTestTag = "shared_error_retry",
                    dismissButtonTestTag = "shared_error_dismiss",
                )
            }
        }
        composeRule.waitForIdle()

        assertTagHasNoLiveRegion(
            "shared_error_banner",
            "Outer RetryDismissErrorBanner Surface must not carry LiveRegion when actions exist",
        )
        composeRule
            .onNodeWithText("Unable to complete action right now.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        assertActionButtonOutsideLiveRegionAndClick("shared_error_retry", requireMinWidth = true)
        assertActionButtonOutsideLiveRegionAndClick("shared_error_dismiss", requireMinWidth = true)

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)

        composeRule.runOnIdle { canRetry = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("shared_error_retry").assertDoesNotExist()
        composeRule
            .onNodeWithTag("shared_error_dismiss")
            .assertIsDisplayed()
            .performClick()
        assertEquals(2, dismissClicks)
    }

    private fun assertTagHasNoLiveRegion(
        tag: String,
        message: String,
    ) {
        val node = composeRule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        assertNull(message, node.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    private fun assertActionButtonOutsideLiveRegionAndClick(
        tag: String,
        requireMinWidth: Boolean = false,
    ) {
        val interaction =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
        if (requireMinWidth) {
            interaction.assertWidthIsAtLeast(48.dp)
        }
        val node = interaction.fetchSemanticsNode()
        assertNull("Action button $tag must not carry LiveRegion", node.config.getOrNull(SemanticsProperties.LiveRegion))
        interaction.performClick()
    }

    @Test
    fun retryDismissErrorBanner_reflowsActionsCleanlyAt200PercentFontScaleOnNarrowWidth() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(darkTheme = false) {
                    Box(modifier = Modifier.width(240.dp)) {
                        RetryDismissErrorBanner(
                            message = "Unable to sync updates right now. Please try again.",
                            canRetry = true,
                            onRetry = {},
                            onDismiss = {},
                            retryLabel = "Retry",
                            dismissLabel = "Dismiss",
                            bannerTestTag = "reflow_error_banner",
                            retryButtonTestTag = "reflow_error_retry",
                            dismissButtonTestTag = "reflow_error_dismiss",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("reflow_error_banner").assertIsDisplayed().getUnclippedBoundsInRoot()
        val retryBounds = composeRule.onNodeWithTag("reflow_error_retry").assertIsDisplayed().getUnclippedBoundsInRoot()
        val dismissBounds = composeRule.onNodeWithTag("reflow_error_dismiss").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Retry button clipped past banner right edge: $retryBounds vs $bannerBounds",
            retryBounds.right <= bannerBounds.right,
        )
        assertTrue(
            "Dismiss button clipped past banner right edge: $dismissBounds vs $bannerBounds",
            dismissBounds.right <= bannerBounds.right,
        )
    }

    @Test
    fun trailingContent_stacksBelowStatusTextAt320dpWidthWithoutClipping() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(320.dp)) {
                    AccessibleStatusBanner(
                        message = "2 messages not sent",
                        severity = AccessibleStatusBannerSeverity.Error,
                        liveRegionMode = LiveRegionMode.Polite,
                        statusTextTestTag = "narrow_320_status",
                        trailingContent = {
                            Button(
                                onClick = {},
                                modifier = Modifier.heightIn(min = 48.dp).testTag("narrow_320_action"),
                            ) {
                                Text("Retry all")
                            }
                        },
                        modifier = Modifier.testTag("narrow_320_banner"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("narrow_320_banner").assertIsDisplayed().getUnclippedBoundsInRoot()
        val statusBounds = composeRule.onNodeWithTag("narrow_320_status").assertIsDisplayed().getUnclippedBoundsInRoot()
        val actionBounds = composeRule.onNodeWithTag("narrow_320_action").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Action should stack below status text at 320dp: $actionBounds vs $statusBounds",
            actionBounds.top >= statusBounds.bottom,
        )
        assertTrue("Action must stay within banner bounds: $actionBounds vs $bannerBounds", actionBounds.right <= bannerBounds.right)
    }

    @Test
    fun politeStatusAnnouncement_exposesNonInteractivePoliteLiveRegionAndUpdatesDescription() {
        var announcement by mutableStateOf("")
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PoliteStatusAnnouncement(
                    announcement = announcement,
                    modifier = Modifier.testTag("polite_status_node"),
                )
            }
        }
        composeRule.waitForIdle()

        val initialNode =
            composeRule
                .onNodeWithTag("polite_status_node")
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals("", initialNode.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull())

        composeRule.runOnIdle { announcement = "Copied PNR 8421904412" }
        composeRule.waitForIdle()

        val updatedNode = composeRule.onNodeWithTag("polite_status_node").fetchSemanticsNode()
        assertEquals(
            "Copied PNR 8421904412",
            updatedNode.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull(),
        )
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
                    hasInteractiveTrailingContent = false,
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
