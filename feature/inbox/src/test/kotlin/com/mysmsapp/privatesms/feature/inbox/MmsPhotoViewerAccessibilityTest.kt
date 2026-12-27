package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MmsPhotoViewerAccessibilityTest {
    @get:Rule(order = 0)
    val registerComposeActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `rejects unmodified and Shift-only zoom keys while accepting Ctrl Alt Meta and unmodified arrow keys`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val photo1 = createSamplePng(File(context.cacheDir, "mms_a11y_1.png"), 320, 200, 0xFF335577.toInt())
        val photo2 = createSamplePng(File(context.cacheDir, "mms_a11y_2.png"), 320, 200, 0xFF775533.toInt())
        val parts =
            listOf(
                ThreadMmsPart(1001L, Uri.fromFile(photo1), "image/png", "mms_a11y_1.png"),
                ThreadMmsPart(1002L, Uri.fromFile(photo2), "image/png", "mms_a11y_2.png"),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                MmsPhotoViewerDialog(parts = parts, initialIndex = 0, onDismiss = {}, onShareClick = {}, onSaveClick = {})
            }
        }
        waitForPhotoViewerImage()

        // Unmodified character keys and Shift-only must not change zoom
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").performKeyInput {
            pressKey(Key.Plus)
            pressKey(Key.Equals)
            pressKey(Key.NumPadAdd)
            pressKey(Key.Minus)
            pressKey(Key.NumPadSubtract)
            pressKey(Key.Zero)
            pressKey(Key.NumPad0)
            keyDown(Key.ShiftLeft)
            pressKey(Key.Equals)
            pressKey(Key.Plus)
            keyUp(Key.ShiftLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("100%").assertIsDisplayed()

        // Non-character directional arrows page without modifiers when unzoomed
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mms_photo_viewer_counter").assertTextEquals("2 / 2")

        composeRule.onNodeWithTag("mms_photo_viewer_dialog").performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mms_photo_viewer_counter").assertTextEquals("1 / 2")

        // Ctrl, Alt, and Meta zoom shortcuts work
        pressDialogShortcut(Key.CtrlLeft, Key.Plus)
        composeRule.onNodeWithText("150%").assertIsDisplayed()

        pressDialogShortcut(Key.AltLeft, Key.NumPadAdd)
        composeRule.onNodeWithText("200%").assertIsDisplayed()

        // Unmodified directional arrows pan without paging while zoomed
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionDown)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mms_photo_viewer_counter").assertTextEquals("1 / 2")

        pressDialogShortcut(Key.MetaLeft, Key.NumPadSubtract)
        composeRule.onNodeWithText("150%").assertIsDisplayed()

        pressDialogShortcut(Key.AltLeft, Key.NumPad0)
        composeRule.onNodeWithText("100%").assertIsDisplayed()
    }

    @Test
    fun `rescues focus across ZoomIn max ZoomOut min ResetZoom and unmounted pan buttons`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val photoFile = createSamplePng(File(context.cacheDir, "mms_a11y_focus.png"), 320, 200, 0xFF224466.toInt())
        val part = ThreadMmsPart(1010L, Uri.fromFile(photoFile), "image/png", "mms_a11y_focus.png")

        withNonTouchKeyboardMode {
            composeRule.setContent {
                MySmsTheme(darkTheme = false) {
                    MmsPhotoViewerDialog(part = part, onDismiss = {}, onShareClick = {}, onSaveClick = {})
                }
            }
            waitForPhotoViewerImage()

            // 1. Focus ZoomIn and activate until max zoom (500%) -> focus moves to ZoomOut
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").assertIsFocused()

            repeat(8) {
                composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").performKeyInput { pressKey(Key.Enter) }
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithText("500%").assertIsDisplayed()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").assertIsNotEnabled()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_out").assertIsEnabled().assertIsFocused()

            // 2. Activate ZoomOut until 100% -> focus moves to ZoomIn
            repeat(8) {
                composeRule.onNodeWithTag("mms_photo_viewer_zoom_out").performKeyInput { pressKey(Key.Enter) }
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithText("100%").assertIsDisplayed()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_out").assertIsNotEnabled()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").assertIsEnabled().assertIsFocused()

            // 3. Zoom in once, focus ResetZoom, activate -> focus moves to ZoomIn
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").performKeyInput { pressKey(Key.Enter) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_reset").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_reset").assertIsFocused()

            composeRule.onNodeWithTag("mms_photo_viewer_zoom_reset").performKeyInput { pressKey(Key.Enter) }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("100%").assertIsDisplayed()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").assertIsEnabled().assertIsFocused()

            assertPanButtonsFocusRescue()
        }
    }

    private fun pressDialogShortcut(
        modifier: Key,
        key: Key,
    ) {
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").performKeyInput {
            keyDown(modifier)
            pressKey(key)
            keyUp(modifier)
        }
        composeRule.waitForIdle()
    }

    private fun assertPanButtonsFocusRescue() {
        val panTags =
            listOf(
                "mms_photo_viewer_pan_left",
                "mms_photo_viewer_pan_up",
                "mms_photo_viewer_pan_down",
                "mms_photo_viewer_pan_right",
            )
        for (panTag in panTags) {
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").performKeyInput { pressKey(Key.Enter) }
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(panTag)
                .performScrollTo()
                .assertIsDisplayed()
                .requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(panTag).assertIsFocused()

            composeRule.onNodeWithTag(panTag).performKeyInput {
                keyDown(Key.CtrlLeft)
                pressKey(Key.Zero)
                keyUp(Key.CtrlLeft)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("100%").assertIsDisplayed()
            composeRule.onNodeWithTag(panTag).assertDoesNotExist()
            composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").assertIsEnabled().assertIsFocused()
        }
    }

    private fun waitForPhotoViewerImage() {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            ShadowLooper.idleMainLooper()
            val loaded =
                composeRule
                    .onAllNodes(hasTestTag("mms_photo_viewer_image"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            if (!loaded) {
                Thread.sleep(15)
            }
            loaded
        }
    }

    private fun createSamplePng(
        target: File,
        width: Int,
        height: Int,
        color: Int,
    ): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        FileOutputStream(target).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return target
    }

    private inline fun withNonTouchKeyboardMode(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        try {
            block()
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }
}
