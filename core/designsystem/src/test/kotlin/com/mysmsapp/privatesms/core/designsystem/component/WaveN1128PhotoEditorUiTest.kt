package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1128PhotoEditorUiTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Before
    fun clearCache() {
        clearSampledLocalImageCache()
    }

    @Test
    fun closeWithoutEditsDismissesImmediatelyAndWithEditsShowsDiscardGuard() {
        val pngBytes = createSamplePhotoBytes(320, 200)
        var dismissCount = 0
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments = listOf(StagedAttachmentItem("draft://d1", "doc.png", StagedAttachmentKind.IMAGE)),
                    initialIndex = 0,
                    onDismiss = { dismissCount++ },
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "discard_editor",
                )
            }
        }
        waitForImageLoaded("discard_editor")

        // No pending edits -> Close dismisses immediately without discard dialog
        composeRule.onNodeWithTag("discard_editor_close").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()

        // Make an edit -> Close opens UnsavedChangesDiscardDialog
        composeRule.onNodeWithTag("discard_editor_rotate").performClick()
        waitForImageLoaded("discard_editor")
        composeRule.onNodeWithTag("discard_editor_close").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertIsDisplayed()
        saveActiveWindowScreenshot(File("/tmp/wave_n1128_discard_dialog.png"))

        // Keep editing preserves transforms and closes confirmation dialog
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("discard_editor_save").assertIsEnabled()

        // Discard dismisses the lightbox
        composeRule.onNodeWithTag("discard_editor_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UnsavedChangesDiscardDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun batchSaveShowsCountLabelAndSavesAllEditedPhotosSequentially() {
        val pngBytes = createSamplePhotoBytes(320, 200)
        val savedUris = mutableListOf<String>()
        var dismissed = false
        val items =
            listOf(
                StagedAttachmentItem("draft://b1", "first.png", StagedAttachmentKind.IMAGE),
                StagedAttachmentItem("draft://b2", "second.png", StagedAttachmentKind.IMAGE),
            )
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments = items,
                    initialIndex = 0,
                    onDismiss = { dismissed = true },
                    onRemoveAttachment = {},
                    onSaveEdit = { item, _ ->
                        savedUris += item.uri
                        true
                    },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "batch_editor",
                )
            }
        }
        waitForImageLoaded("batch_editor")

        composeRule.onNodeWithTag("batch_editor_rotate").performClick()
        waitForImageLoaded("batch_editor")
        composeRule.onNodeWithTag("batch_editor_next").performClick()
        waitForImageLoaded("batch_editor")

        // Photo 1 edit keeps Save enabled even on unedited photo 2
        composeRule.onNodeWithTag("batch_editor_save").assertIsEnabled()

        // Edit photo 2 -> Save shows count label "Save (2)"
        composeRule.onNodeWithTag("batch_editor_rotate").performClick()
        waitForImageLoaded("batch_editor")
        composeRule
            .onNodeWithTag("batch_editor_save")
            .assertIsEnabled()
            .assertTextContains("Save (2)")
            .assertContentDescriptionEquals("Save (2) edited photos")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("draft://b1", "draft://b2"), savedUris)
        assertTrue(dismissed)
    }

    @Test
    fun stateRestorationPreservesRotationCropPresetAndCropMode() {
        val pngBytes = createSamplePhotoBytes(320, 200)
        val restorationTester = StateRestorationTester(composeRule)
        var savedTransform: StagedPhotoTransform? = null
        restorationTester.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments = listOf(StagedAttachmentItem("draft://r1", "restore.png", StagedAttachmentKind.IMAGE)),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, transform ->
                        savedTransform = transform
                        true
                    },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "restore_editor",
                )
            }
        }
        waitForImageLoaded("restore_editor")

        composeRule.onNodeWithTag("restore_editor_rotate").performClick()
        waitForImageLoaded("restore_editor")
        composeRule.onNodeWithTag("restore_editor_crop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_editor_aspect_1_1").performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        waitForImageLoaded("restore_editor")

        // Crop mode, aspect presets, and pending edits survive restoration
        composeRule.onNodeWithTag("restore_editor_aspect_presets").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_editor_save").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(90, savedTransform?.normalizedRotationDegrees)
        assertFalse(savedTransform?.cropRect?.isFull ?: true)
    }

    @Test
    fun pendingCropPreviewOverlayRemainsVisibleAfterExitingCropModeUntilReset() {
        val pngBytes = createSamplePhotoBytes(320, 200)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments = listOf(StagedAttachmentItem("draft://p1", "crop_preview.png", StagedAttachmentKind.IMAGE)),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "preview_crop_editor",
                )
            }
        }
        waitForImageLoaded("preview_crop_editor")

        composeRule.onNodeWithTag("preview_crop_editor_pending_crop_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_crop_editor_crop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_crop_editor_aspect_1_1").performClick()
        composeRule.waitForIdle()

        // Exit crop mode -> read-only pending crop preview overlay stays visible
        composeRule.onNodeWithTag("preview_crop_editor_crop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_crop_editor_crop_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_crop_editor_pending_crop_overlay").assertIsDisplayed()
        saveActiveWindowScreenshot(File("/tmp/wave_n1128_pending_crop_preview.png"))

        // Reset clears pending crop preview overlay
        composeRule.onNodeWithTag("preview_crop_editor_reset").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_crop_editor_pending_crop_overlay").assertDoesNotExist()
    }

    @Test
    fun failedImageLoadShowsRetryDisablesEditControlsAndRecoversOnRetry() {
        val pngBytes = createSamplePhotoBytes(320, 200)
        val attempts = AtomicInteger(0)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments = listOf(StagedAttachmentItem("draft://retry1", "flaky.png", StagedAttachmentKind.IMAGE)),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = {
                        if (attempts.incrementAndGet() == 1) null else ByteArrayInputStream(pngBytes)
                    },
                    testTagPrefix = "retry_editor",
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("retry_editor_retry_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("retry_editor_retry_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("retry_editor_rotate").assertIsNotEnabled()
        composeRule.onNodeWithTag("retry_editor_crop").assertIsNotEnabled()
        composeRule.onNodeWithTag("retry_editor_save").assertIsNotEnabled()
        composeRule.onNodeWithTag("retry_editor_remove").assertIsEnabled()
        composeRule.onNodeWithTag("retry_editor_close").assertIsEnabled()
        saveActiveWindowScreenshot(File("/tmp/wave_n1128_retry_error_state.png"))

        composeRule.onNodeWithTag("retry_editor_retry_btn").performClick()
        waitForImageLoaded("retry_editor")

        assertEquals(2, attempts.get())
        composeRule.onNodeWithTag("retry_editor_rotate").assertIsEnabled()
        composeRule.onNodeWithTag("retry_editor_crop").assertIsEnabled()
    }

    private fun waitForImageLoaded(prefix: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("${prefix}_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createSamplePhotoBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(24, 58, 92))
        val paint = Paint().apply { color = Color.rgb(240, 180, 60) }
        canvas.drawRect(24f, 24f, width - 24f, height - 24f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) / 4f, paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun saveActiveWindowScreenshot(target: File) {
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        val windowManagerGlobalClass = Class.forName("android.view.WindowManagerGlobal")
        val instance = windowManagerGlobalClass.getMethod("getInstance").invoke(null)

        @Suppress("UNCHECKED_CAST")
        val views =
            windowManagerGlobalClass
                .getDeclaredField("mViews")
                .apply { isAccessible = true }
                .get(instance) as? List<View>
        val rootView = views?.lastOrNull { it.width > 0 && it.height > 0 } ?: return
        val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        rootView.draw(canvas)
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
    }
}
