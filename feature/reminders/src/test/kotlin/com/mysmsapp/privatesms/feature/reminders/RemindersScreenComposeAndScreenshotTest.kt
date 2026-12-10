package com.mysmsapp.privatesms.feature.reminders

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
class RemindersScreenComposeAndScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remindersScreen_surfacesExactAlarmBanner_perSegmentRetryControls_andDirectBootHydratedCards() {
        var allowExactClicked = 0
        var retriedSmsUuid: String? = null

        composeRule.setContent {
            PrivateSmsTheme(useSchedulerPalette = true) {
                RemindersScreen(
                    state = RemindersUiState.previewMockupState(),
                    onBackClick = {},
                    onAllowExactTimingClick = { allowExactClicked++ },
                    onRetryFailedSmsPartsClick = { retriedSmsUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Reminders")[0].assertIsDisplayed()
        composeRule.onNodeWithText("Exact timing paused").assertIsDisplayed()
        composeRule.onNodeWithText("Allow Exact Timing").assertIsDisplayed()
        composeRule.onNodeWithText("Locked-reboot ready", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled SMS needs attention (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Part 3 of 3: Failed (No mobile service)").assertIsDisplayed()
        composeRule.onNodeWithText("Retry 1 Failed Part").assertIsDisplayed()

        // Verify touch targets >= 48.dp
        val allowBounds = composeRule.onNodeWithTag("allow_exact_timing_button").fetchSemanticsNode().boundsInRoot
        val allowHeightDp = with(composeRule.density) { allowBounds.height.toDp() }
        assertTrue("Allow Exact Timing button height ($allowHeightDp) must be >= 48.dp", allowHeightDp >= 48.dp)

        val retryTag = "retry_failed_parts_button_11111111-2222-4333-8444-555555555555"
        val retryBounds = composeRule.onNodeWithTag(retryTag).fetchSemanticsNode().boundsInRoot
        val retryHeightDp = with(composeRule.density) { retryBounds.height.toDp() }
        assertTrue("Retry Failed Parts button height ($retryHeightDp) must be >= 48.dp", retryHeightDp >= 48.dp)

        val screenshotFile = File("/tmp/reminders_screen_exact_alarm.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Reminders screenshot must be non-empty", screenshotFile.length() > 1024)

        composeRule.onNodeWithTag("allow_exact_timing_button").performClick()
        composeRule.onNodeWithTag(retryTag).performClick()
        composeRule.waitForIdle()

        assertEquals(1, allowExactClicked)
        assertEquals("11111111-2222-4333-8444-555555555555", retriedSmsUuid)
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
