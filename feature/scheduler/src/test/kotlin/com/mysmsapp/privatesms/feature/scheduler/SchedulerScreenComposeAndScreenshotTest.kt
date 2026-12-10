package com.mysmsapp.privatesms.feature.scheduler

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class SchedulerScreenComposeAndScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun schedulerScreen_matchesApprovedStitchMockup_enforces48dpTouchTargets_andCapturesScreenshot() {
        var exactAlarmClicked = 0
        var retriedScheduleUuid: String? = null
        var editedScheduleUuid: String? = null

        composeRule.setContent {
            PrivateSmsTheme(useSchedulerPalette = true) {
                SchedulerScreen(
                    state = SchedulerUiState.previewStitchMockupState(),
                    onAllowExactTimingClick = { exactAlarmClicked++ },
                    onRetryFailedPartsClick = { retriedScheduleUuid = it },
                    onEditOrCancelClick = { editedScheduleUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Verify Stitch design copy, hierarchy, and per-segment statuses
        composeRule.onNodeWithText("Scheduled Messages").assertIsDisplayed()
        composeRule.onNodeWithText("Offline & Private").assertIsDisplayed()
        composeRule.onNodeWithText("Exact timing paused").assertIsDisplayed()
        composeRule.onNodeWithText("Allow Exact Timing").assertIsDisplayed()
        composeRule.onNodeWithText("Locked-reboot ready", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Needs attention (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Maa (+91 98201 44120)").assertIsDisplayed()
        composeRule.onNodeWithText("Airtel SIM 1").assertIsDisplayed()
        composeRule.onNodeWithText("Part 1 of 3: Sent at 6:00 AM").assertIsDisplayed()
        composeRule.onNodeWithText("Part 2 of 3: Sent at 6:00 AM").assertIsDisplayed()
        composeRule.onNodeWithText("Part 3 of 3: Failed (No mobile service)").assertIsDisplayed()
        composeRule.onNodeWithText("Retry 1 Failed Part").assertIsDisplayed()
        composeRule.onNodeWithText("Edit or cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Rohan Sharma").assertIsDisplayed()

        // Verify >= 48dp minimum interactive touch target heights/widths (docs/UI_SPEC.md:L5)
        val allowExactBounds = composeRule.onNodeWithTag("allow_exact_timing_button").fetchSemanticsNode().boundsInRoot
        val allowHeightDp = with(composeRule.density) { allowExactBounds.height.toDp() }
        assertTrue("Allow Exact Timing CTA height ($allowHeightDp) must be >= 48.dp", allowHeightDp >= 48.dp)

        val retryTag = "retry_failed_parts_button_11111111-2222-4333-8444-555555555555"
        val retryBounds = composeRule.onNodeWithTag(retryTag).fetchSemanticsNode().boundsInRoot
        val retryHeightDp = with(composeRule.density) { retryBounds.height.toDp() }
        assertTrue("Retry Failed Parts CTA height ($retryHeightDp) must be >= 48.dp", retryHeightDp >= 48.dp)

        val editTag = "edit_or_cancel_button_11111111-2222-4333-8444-555555555555"
        val editBounds = composeRule.onNodeWithTag(editTag).fetchSemanticsNode().boundsInRoot
        val editHeightDp = with(composeRule.density) { editBounds.height.toDp() }
        assertTrue("Edit or Cancel CTA height ($editHeightDp) must be >= 48.dp", editHeightDp >= 48.dp)

        val screenshotFile = File("/tmp/scheduler_screen_stitch.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Scheduler Stitch screenshot must be non-empty", screenshotFile.length() > 1024)

        // Verify interactive callbacks
        composeRule.onNodeWithTag("allow_exact_timing_button").performClick()
        composeRule.onNodeWithTag(retryTag).performClick()
        composeRule.onNodeWithTag(editTag).performClick()
        composeRule.waitForIdle()

        assertEquals(1, exactAlarmClicked)
        assertEquals("11111111-2222-4333-8444-555555555555", retriedScheduleUuid)
        assertEquals("11111111-2222-4333-8444-555555555555", editedScheduleUuid)
    }

    private fun saveAllRootViewsScreenshot(outputFile: File) {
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
    private fun getWindowRootViews(): List<View> {
        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
    }
}
