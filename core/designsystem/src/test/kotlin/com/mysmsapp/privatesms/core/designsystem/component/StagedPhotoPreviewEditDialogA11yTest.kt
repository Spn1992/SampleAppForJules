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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import android.view.KeyEvent as AndroidKeyEvent

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class StagedPhotoPreviewEditDialogA11yTest {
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
    fun stagedPhotoPreviewEditDialogPassesAllSemanticsInvariantsInPreviewAndCropModes() {
        val whitePhotoBytes = createSolidPhotoBytes(width = 320, height = 240, color = Color.WHITE)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://white1", "white_receipt.png", StagedAttachmentKind.IMAGE),
                            StagedAttachmentItem("draft://white2", "white_receipt_2.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = { ByteArrayInputStream(whitePhotoBytes) },
                    testTagPrefix = "a11y_editor",
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("a11y_editor_zoom_controls").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertAllComposeSemanticsInvariants(composeRule.onNodeWithTag("a11y_editor_dialog").fetchSemanticsNode())
        val cropNodePreview = composeRule.onNodeWithTag("a11y_editor_crop").fetchSemanticsNode()
        assertEquals(ToggleableState.Off, cropNodePreview.config.getOrNull(SemanticsProperties.ToggleableState))
        assertNull(cropNodePreview.config.getOrNull(SemanticsProperties.Selected))

        // Enter crop mode
        composeRule.onNodeWithTag("a11y_editor_crop").performClick()
        composeRule.waitForIdle()

        // Crop mode invariants
        assertAllComposeSemanticsInvariants(composeRule.onNodeWithTag("a11y_editor_dialog").fetchSemanticsNode())
        val cropNodeActive = composeRule.onNodeWithTag("a11y_editor_crop").fetchSemanticsNode()
        assertEquals(ToggleableState.On, cropNodeActive.config.getOrNull(SemanticsProperties.ToggleableState))
        assertNull(cropNodeActive.config.getOrNull(SemanticsProperties.Selected))

        // Verify aspect presets container has SelectableGroup and RadioButton children
        val presetGroupNode = composeRule.onNodeWithTag("a11y_editor_aspect_presets").fetchSemanticsNode()
        assertTrue(SemanticsProperties.SelectableGroup in presetGroupNode.config)
        listOf("free", "1_1", "4_3", "16_9").forEach { suffix ->
            val chipNode = composeRule.onNodeWithTag("a11y_editor_aspect_$suffix").fetchSemanticsNode()
            assertEquals(Role.RadioButton, chipNode.config.getOrNull(SemanticsProperties.Role))
            assertTrue(SemanticsProperties.Selected in chipNode.config)
        }

        saveActiveWindowScreenshot(File("/tmp/wave_n1096_crop_white_photo.png"))
    }

    @Test
    fun stagedPhotoPreviewEditDialogRestoresSinglePointerZoomAndPanInPreviewMode() {
        val pngBytes = createSamplePhotoBytes(width = 320, height = 200)
        composeRule.setContent {
            MySmsTheme(darkTheme = true) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://zoom1", "receipt_zoom.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "zoom_editor",
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("zoom_editor_zoom_controls").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("zoom_editor_zoom_controls").assertIsDisplayed()
        composeRule
            .onNodeWithTag("zoom_editor_zoom_in")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag("zoom_editor_zoom_out").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("zoom_editor_zoom_reset").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag("zoom_editor_zoom_level").assertIsDisplayed()

        composeRule.onNodeWithTag("zoom_editor_zoom_in").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("150%").assertIsDisplayed()
        composeRule.onNodeWithTag("zoom_editor_zoom_out").assertIsEnabled()
        composeRule.onNodeWithTag("zoom_editor_zoom_reset").assertIsEnabled()
        listOf("pan_left", "pan_up", "pan_down", "pan_right").forEach { panTag ->
            composeRule
                .onNodeWithTag("zoom_editor_$panTag")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
        }
        composeRule.waitForIdle()
        saveActiveWindowScreenshot(File("/tmp/wave_n1096_preview_zoom.png"))

        composeRule.onNodeWithTag("zoom_editor_zoom_reset").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("100%").assertIsDisplayed()
        composeRule.onNodeWithTag("zoom_editor_pan_left").assertDoesNotExist()

        composeRule.onNodeWithTag("zoom_editor_crop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("zoom_editor_zoom_controls").assertDoesNotExist()

        composeRule.onNodeWithTag("zoom_editor_crop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("zoom_editor_zoom_controls").assertIsDisplayed()
    }

    @Test
    fun stagedPhotoPreviewEditDialogSupportsSinglePointerCropMoveAndResizeButtons() {
        val pngBytes = createSamplePhotoBytes(width = 320, height = 200)
        var savedTransform: StagedPhotoTransform? = null
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://crop_step", "step_crop.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, transform ->
                        savedTransform = transform
                        true
                    },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "step_editor",
                )
            }
        }
        waitForEditorImage("step_editor")

        composeRule.onNodeWithTag("step_editor_crop").performClick()
        composeRule.waitForIdle()

        val stepTags =
            listOf(
                "crop_move_left",
                "crop_move_up",
                "crop_move_down",
                "crop_move_right",
                "crop_shrink",
                "crop_expand",
            )
        stepTags.forEach { suffix ->
            composeRule
                .onNodeWithTag("step_editor_$suffix")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
        }

        composeRule.onNodeWithTag("step_editor_crop_shrink").performClick()
        composeRule.onNodeWithTag("step_editor_crop_shrink").performClick()
        composeRule.onNodeWithTag("step_editor_crop_move_right").performClick()
        composeRule.onNodeWithTag("step_editor_crop_move_down").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("step_editor_status").assertIsDisplayed()
        composeRule.onNodeWithTag("step_editor_save").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        val crop = savedTransform?.cropRect
        assertNotNull(crop)
        assertFalse(crop!!.isFull)
        assertTrue("Expected crop shifted right (left=${crop.left})", crop.left > 0.05f)
        assertTrue("Expected crop shifted down (top=${crop.top})", crop.top > 0.05f)
        assertTrue("Expected crop width shrunk (width=${crop.width})", crop.width < 0.95f)
        assertTrue("Expected crop height shrunk (height=${crop.height})", crop.height < 0.95f)
    }

    @Test
    fun resolveCropModeKeyEventTranslatesAndResizesWithoutTrappingNavigationKeys() {
        var rect = NormalizedCropRect(left = 0.2f, top = 0.2f, right = 0.8f, bottom = 0.8f)

        val shiftedRight =
            resolveCropModeKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_RIGHT),
                cropRect = rect,
                preset = PhotoCropAspectPreset.FREE,
                imageAspectRatio = 1f,
                step = 0.1f,
            )
        assertNotNull(shiftedRight)
        rect = shiftedRight!!
        assertEquals(0.3f, rect.left, 0.001f)
        assertEquals(0.9f, rect.right, 0.001f)

        val shiftedUp =
            resolveCropModeKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_UP),
                cropRect = rect,
                preset = PhotoCropAspectPreset.FREE,
                imageAspectRatio = 1f,
                step = 0.1f,
            )
        assertNotNull(shiftedUp)
        rect = shiftedUp!!
        assertEquals(0.1f, rect.top, 0.001f)
        assertEquals(0.7f, rect.bottom, 0.001f)

        val widthBefore = rect.width
        val shrunk =
            resolveCropModeKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.META_SHIFT_ON),
                cropRect = rect,
                preset = PhotoCropAspectPreset.FREE,
                imageAspectRatio = 1f,
                step = 0.1f,
            )
        assertNotNull(shrunk)
        rect = shrunk!!
        assertTrue(rect.width < widthBefore)

        listOf(
            keyEvent(AndroidKeyEvent.KEYCODE_TAB),
            keyEvent(AndroidKeyEvent.KEYCODE_TAB, AndroidKeyEvent.META_SHIFT_ON),
            keyEvent(AndroidKeyEvent.KEYCODE_ESCAPE),
            keyEvent(AndroidKeyEvent.KEYCODE_BACK),
            keyEvent(AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.META_CTRL_ON),
            keyEvent(AndroidKeyEvent.KEYCODE_DPAD_RIGHT, action = AndroidKeyEvent.ACTION_UP),
        ).forEach { nonCropKey ->
            assertNull(
                resolveCropModeKeyEvent(
                    event = nonCropKey,
                    cropRect = rect,
                    preset = PhotoCropAspectPreset.FREE,
                    imageAspectRatio = 1f,
                ),
            )
        }
    }

    @Test
    fun stagedPhotoPreviewEditDialogSaveButtonAnnouncesSavingState() {
        val pngBytes = createSamplePhotoBytes(width = 200, height = 200)
        val saveGate = CompletableDeferred<Boolean>()
        var dismissed = false

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://save_state", "saving.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = { dismissed = true },
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> saveGate.await() },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "save_state_editor",
                )
            }
        }
        waitForEditorImage("save_state_editor")

        composeRule
            .onNodeWithTag("save_state_editor_save")
            .assertContentDescriptionEquals("Save edited photo")

        composeRule.onNodeWithTag("save_state_editor_rotate").performClick()
        waitForEditorImage("save_state_editor")
        composeRule.onNodeWithTag("save_state_editor_save").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("save_state_editor_save")
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Saving edited photo")

        saveGate.complete(true)
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun stagedPhotoPreviewEditDialogAssignsSequentialTraversalOrderToTopPagerNavAndBottomOverlay() {
        val pngBytes = createSamplePhotoBytes(width = 200, height = 200)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://t1", "first.png", StagedAttachmentKind.IMAGE),
                            StagedAttachmentItem("draft://t2", "second.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    onSaveEdit = { _, _ -> true },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "traversal_editor",
                )
            }
        }
        composeRule.waitForIdle()

        val root = composeRule.onNodeWithTag("traversal_editor_dialog").fetchSemanticsNode()
        val traversalIndices = collectTraversalIndices(root)
        assertTrue("Expected top bar traversalIndex 0f in $traversalIndices", 0f in traversalIndices)
        assertTrue("Expected pager traversalIndex 1f in $traversalIndices", 1f in traversalIndices)
        assertTrue("Expected page nav traversalIndex 2f in $traversalIndices", 2f in traversalIndices)
        assertTrue("Expected bottom overlay traversalIndex 3f in $traversalIndices", 3f in traversalIndices)

        val bottomNode = composeRule.onNodeWithTag("traversal_editor_bottom_controls").fetchSemanticsNode()
        var ancestor: SemanticsNode? = bottomNode
        var foundTraversal3 = false
        while (ancestor != null) {
            if (ancestor.config.getOrNull(SemanticsProperties.TraversalIndex) == 3f) {
                foundTraversal3 = true
                break
            }
            ancestor = ancestor.parent
        }
        assertTrue("Expected bottom_controls inside traversalIndex=3f group", foundTraversal3)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h568dp-xxhdpi")
    fun stagedPhotoPreviewEditDialogReflowsTopBarAndScrollsBottomBarAt200PercentFontScaleOn320dp() {
        val pngBytes = createSamplePhotoBytes(width = 320, height = 240)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(darkTheme = false) {
                    StagedPhotoPreviewEditDialog(
                        attachments =
                            listOf(
                                StagedAttachmentItem(
                                    "draft://reflow",
                                    "receipt_2026_12_29_long_filename.png",
                                    StagedAttachmentKind.IMAGE,
                                ),
                            ),
                        initialIndex = 0,
                        onDismiss = {},
                        onRemoveAttachment = {},
                        onSaveEdit = { _, _ -> true },
                        openInputStream = { ByteArrayInputStream(pngBytes) },
                        testTagPrefix = "reflow_editor",
                    )
                }
            }
        }
        waitForEditorImage("reflow_editor")

        val titleBounds =
            composeRule
                .onNodeWithText("receipt_2026_12_29_long_filename.png")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val saveBounds =
            composeRule
                .onNodeWithTag("reflow_editor_save")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected title width >= 180.dp when reflowed on 320dp viewport, got ${titleBounds.width}",
            titleBounds.width >= 180.dp,
        )
        assertTrue(
            "Expected title stacked above Save button (titleBottom=${titleBounds.bottom}, saveTop=${saveBounds.top})",
            titleBounds.bottom <= saveBounds.top + 1.dp,
        )

        composeRule.onNodeWithTag("reflow_editor_crop").performClick()
        composeRule.waitForIdle()

        val bottomControlsNode = composeRule.onNodeWithTag("reflow_editor_bottom_controls").fetchSemanticsNode()
        assertTrue(
            "Expected vertical scroll semantics on bottom bar",
            hasScrollByDescendant(bottomControlsNode),
        )
        composeRule.onNodeWithTag("reflow_editor_crop_expand").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("reflow_editor_reset").performScrollTo().assertIsDisplayed()

        saveActiveWindowScreenshot(File("/tmp/wave_n1096_reflow_320dp_200pct.png"))
    }

    private fun waitForEditorImage(prefix: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("${prefix}_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun assertAllComposeSemanticsInvariants(root: SemanticsNode) {
        root.assertSubtreeVoiceLabelAndToggleSemantics()
        root.assertSelectableGroupChildrenAreSelectable()
        root.assertNoNestedInteractiveNodes()
        root.assertClickableNodesHaveRole()
    }

    private fun collectTraversalIndices(node: SemanticsNode): Set<Float> {
        val result = mutableSetOf<Float>()

        fun walk(current: SemanticsNode) {
            current.config.getOrNull(SemanticsProperties.TraversalIndex)?.let { result += it }
            current.children.forEach { walk(it) }
        }
        walk(node)
        return result
    }

    private fun hasScrollByDescendant(node: SemanticsNode): Boolean {
        if (SemanticsActions.ScrollBy in node.config) return true
        return node.children.any { hasScrollByDescendant(it) }
    }

    private fun keyEvent(
        keyCode: Int,
        metaState: Int = 0,
        action: Int = AndroidKeyEvent.ACTION_DOWN,
    ): KeyEvent = KeyEvent(AndroidKeyEvent(0L, 0L, action, keyCode, 0, metaState))

    private fun createSolidPhotoBytes(
        width: Int,
        height: Int,
        color: Int,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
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
