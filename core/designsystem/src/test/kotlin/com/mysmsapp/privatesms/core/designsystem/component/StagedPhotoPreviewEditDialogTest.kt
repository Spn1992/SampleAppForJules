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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class StagedPhotoPreviewEditDialogTest {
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
    fun normalizedCropRectClampsOutOfBoundsAndInvertedCoordinates() {
        val outOfBounds = NormalizedCropRect(left = -0.5f, top = -0.2f, right = 1.4f, bottom = 1.8f).clamped()
        assertEquals(0f, outOfBounds.left, 0.0001f)
        assertEquals(0f, outOfBounds.top, 0.0001f)
        assertEquals(1f, outOfBounds.right, 0.0001f)
        assertEquals(1f, outOfBounds.bottom, 0.0001f)

        val inverted = NormalizedCropRect(left = 0.9f, top = 0.85f, right = 0.2f, bottom = 0.1f).clamped()
        assertTrue(inverted.width >= NormalizedCropRect.MIN_CROP_FRACTION - 0.0001f)
        assertTrue(inverted.height >= NormalizedCropRect.MIN_CROP_FRACTION - 0.0001f)
        assertTrue(inverted.left >= 0f && inverted.right <= 1f)
        assertTrue(inverted.top >= 0f && inverted.bottom <= 1f)
    }

    @Test
    fun aspectRatioPresetsProduceCenteredProportionalCropRects() {
        val imageAspect = 2f // e.g., 1600x800 landscape
        val square = fitCropRectToAspectPreset(PhotoCropAspectPreset.SQUARE_1_1, imageAspect)
        assertEquals(1f, (square.width * imageAspect) / square.height, 0.01f)
        assertEquals(0.25f, square.left, 0.01f)
        assertEquals(0.75f, square.right, 0.01f)

        val fourThree = fitCropRectToAspectPreset(PhotoCropAspectPreset.FOUR_THREE_4_3, imageAspect)
        assertEquals(4f / 3f, (fourThree.width * imageAspect) / fourThree.height, 0.01f)

        val sixteenNine = fitCropRectToAspectPreset(PhotoCropAspectPreset.SIXTEEN_NINE_16_9, imageAspect)
        assertEquals(16f / 9f, (sixteenNine.width * imageAspect) / sixteenNine.height, 0.01f)

        val free = fitCropRectToAspectPreset(PhotoCropAspectPreset.FREE, imageAspect)
        assertTrue(free.isFull)
    }

    @Test
    fun translateAndResizeCropRectStayClampedWithinUnitSquare() {
        val initial = NormalizedCropRect(0.2f, 0.2f, 0.6f, 0.6f)
        val shifted = translateNormalizedCropRect(initial, deltaX = 0.8f, deltaY = -0.5f)
        assertEquals(0.6f, shifted.left, 0.001f)
        assertEquals(1.0f, shifted.right, 0.001f)
        assertEquals(0.0f, shifted.top, 0.001f)
        assertEquals(0.4f, shifted.bottom, 0.001f)

        val resized =
            resizeNormalizedCropRect(
                rect = initial,
                handle = CropHandle.TOP_LEFT,
                deltaX = 0.5f,
                deltaY = 0.5f,
                preset = PhotoCropAspectPreset.FREE,
                imageAspectRatio = 1f,
            )
        assertTrue(resized.width >= NormalizedCropRect.MIN_CROP_FRACTION - 0.001f)
        assertTrue(resized.height >= NormalizedCropRect.MIN_CROP_FRACTION - 0.001f)
        assertEquals(0.6f, resized.right, 0.001f)
        assertEquals(0.6f, resized.bottom, 0.001f)

        val fitted = computeFittedImageRect(IntSize(400, 800), IntSize(200, 100))
        assertEquals(400f, fitted.width, 0.1f)
        assertEquals(200f, fitted.height, 0.1f)
        assertEquals(300f, fitted.top, 0.1f)
    }

    @Test
    fun stagedAttachmentStripImageTileInvokesPreviewIndependentlyFromCloseButton() {
        val previewedIndices = mutableListOf<Int>()
        val removedUris = mutableListOf<String>()
        val items =
            listOf(
                StagedAttachmentItem("content://test/photo_0.jpg", "receipt.jpg", StagedAttachmentKind.IMAGE),
                StagedAttachmentItem("content://test/photo_1.jpg", "boarding_pass.jpg", StagedAttachmentKind.IMAGE),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedAttachmentStrip(
                    attachments = items,
                    onRemoveAttachment = { removedUris += it },
                    onPreviewAttachment = { previewedIndices += it },
                    stripTestTag = "editable_strip",
                    removeButtonTestTag = { idx -> "remove_btn_$idx" },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Preview or edit receipt.jpg")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(0), previewedIndices)
        assertTrue(removedUris.isEmpty())

        composeRule
            .onNodeWithTag("remove_btn_1")
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf("content://test/photo_1.jpg"), removedUris)
        assertEquals(listOf(0), previewedIndices)
    }

    @Test
    fun stagedAttachmentStripWithoutPreviewCallbackKeepsImageTileNonClickable() {
        val items =
            listOf(
                StagedAttachmentItem("content://test/photo_0.jpg", "readonly.jpg", StagedAttachmentKind.IMAGE),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedAttachmentStrip(
                    attachments = items,
                    onRemoveAttachment = null,
                    onPreviewAttachment = null,
                    stripTestTag = "readonly_image_strip",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preview_attachment_0").assertDoesNotExist()
        composeRule
            .onNode(hasClickAction())
            .assertDoesNotExist()
    }

    @Test
    fun stagedPhotoPreviewEditDialogExposesTalkBackLabelsRotateCropPresetsResetSaveAndRemove() {
        val pngBytes = createSamplePhotoBytes(width = 320, height = 200)
        var savedTransform: StagedPhotoTransform? = null
        val removedUris = mutableListOf<String>()
        var dismissed = false

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                var items by remember {
                    mutableStateOf(
                        listOf(
                            StagedAttachmentItem("draft://img1", "receipt_01.png", StagedAttachmentKind.IMAGE),
                            StagedAttachmentItem("draft://img2", "receipt_02.png", StagedAttachmentKind.IMAGE),
                        ),
                    )
                }
                StagedPhotoPreviewEditDialog(
                    attachments = items,
                    initialIndex = 0,
                    onDismiss = { dismissed = true },
                    onRemoveAttachment = { uri ->
                        removedUris += uri
                        items = items.filterNot { it.uri == uri }
                    },
                    onSaveEdit = { _, transform ->
                        savedTransform = transform
                        true
                    },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "test_photo_editor",
                )
            }
        }
        waitForEditorImage("test_photo_editor")

        assertPrimaryEditorTalkBackLabels()
        saveActiveWindowScreenshot(File("/tmp/wave_n1087_photo_lightbox_preview.png"))

        // Rotate 90 degrees clockwise -> enables Reset and Save
        composeRule.onNodeWithTag("test_photo_editor_rotate").performClick()
        waitForEditorImage("test_photo_editor")
        composeRule.onNodeWithTag("test_photo_editor_reset").assertIsEnabled()
        composeRule.onNodeWithTag("test_photo_editor_save").assertIsEnabled()

        // Toggle crop mode -> reveals aspect preset chips with TalkBack labels
        composeRule.onNodeWithTag("test_photo_editor_crop").performClick()
        composeRule.waitForIdle()
        assertCropPresetTalkBackLabels()

        // Select 1:1 preset
        composeRule.onNodeWithTag("test_photo_editor_aspect_1_1").performClick()
        composeRule.waitForIdle()
        saveActiveWindowScreenshot(File("/tmp/wave_n1087_photo_lightbox_crop.png"))

        // Reset clears rotation & crop, then rotate again and Save
        composeRule.onNodeWithTag("test_photo_editor_reset").performClick()
        waitForEditorImage("test_photo_editor")
        composeRule.onNodeWithTag("test_photo_editor_save").assertIsNotEnabled()
        composeRule.onNodeWithTag("test_photo_editor_rotate").performClick()
        waitForEditorImage("test_photo_editor")
        composeRule.onNodeWithTag("test_photo_editor_save").performClick()
        composeRule.waitForIdle()

        assertEquals(90, savedTransform?.normalizedRotationDegrees)
        assertTrue(dismissed)
        assertFalse(removedUris.isNotEmpty())
    }

    private fun waitForEditorImage(prefix: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("${prefix}_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun assertPrimaryEditorTalkBackLabels() {
        composeRule.onNodeWithContentDescription("Close photo viewer").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rotate photo 90 degrees clockwise").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Toggle crop overlay").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Reset rotation and crop").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Remove staged photo").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithContentDescription("Save edited photo").assertIsDisplayed().assertIsNotEnabled()
    }

    private fun assertCropPresetTalkBackLabels() {
        composeRule.onNodeWithContentDescription("Crop selection area").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Free, crop aspect ratio").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("1:1, square crop aspect ratio").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("4:3, crop aspect ratio").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("16:9, crop aspect ratio").assertIsDisplayed()
    }

    @Test
    fun stagedPhotoPreviewEditDialogRemoveAdvancesOrDismissesWhenLastRemoved() {
        val pngBytes = createSamplePhotoBytes(width = 160, height = 160)
        val removed = mutableListOf<String>()
        var dismissed = false

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                var items by remember {
                    mutableStateOf(
                        listOf(
                            StagedAttachmentItem("draft://img1", "first.png", StagedAttachmentKind.IMAGE),
                            StagedAttachmentItem("draft://img2", "second.png", StagedAttachmentKind.IMAGE),
                        ),
                    )
                }
                StagedPhotoPreviewEditDialog(
                    attachments = items,
                    initialIndex = 0,
                    onDismiss = { dismissed = true },
                    onRemoveAttachment = { uri ->
                        removed += uri
                        items = items.filterNot { it.uri == uri }
                    },
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    testTagPrefix = "remove_test_editor",
                )
            }
        }
        composeRule.waitForIdle()

        // Remove first photo -> stays open for second photo
        composeRule.onNodeWithTag("remove_test_editor_remove").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("draft://img1"), removed)
        assertFalse(dismissed)

        // Remove last photo -> dismisses dialog
        composeRule.onNodeWithTag("remove_test_editor_remove").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("draft://img1", "draft://img2"), removed)
        assertTrue(dismissed)
    }

    @Test
    fun rotatingAndResettingLoadedPhotoPerformsZeroExtraOpenInputStreamCalls() {
        val pngBytes = createSamplePhotoBytes(width = 320, height = 200)
        val openCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedPhotoPreviewEditDialog(
                    attachments =
                        listOf(
                            StagedAttachmentItem("draft://cached_1", "cached.png", StagedAttachmentKind.IMAGE),
                        ),
                    initialIndex = 0,
                    onDismiss = {},
                    onRemoveAttachment = {},
                    openInputStream = {
                        openCount.incrementAndGet()
                        ByteArrayInputStream(pngBytes)
                    },
                    testTagPrefix = "cache_rot_editor",
                )
            }
        }
        waitForEditorImage("cache_rot_editor")
        assertEquals(1, openCount.get())

        repeat(4) {
            composeRule.onNodeWithTag("cache_rot_editor_rotate").performClick()
            waitForEditorImage("cache_rot_editor")
        }
        composeRule.onNodeWithTag("cache_rot_editor_rotate").performClick()
        waitForEditorImage("cache_rot_editor")
        composeRule.onNodeWithTag("cache_rot_editor_reset").performClick()
        waitForEditorImage("cache_rot_editor")

        assertEquals(1, openCount.get())
    }

    @Test
    fun baseBitmapCacheSeparatesOwnershipEvictsAndRecyclesDeterministically() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val pngBytes = createSamplePhotoBytes(width = 160, height = 100)
            val openCount = AtomicInteger(0)
            val cache = StagedPhotoPreviewBaseBitmapCache(maxEntries = 2)
            val opener: (String) -> ByteArrayInputStream = {
                openCount.incrementAndGet()
                ByteArrayInputStream(pngBytes)
            }

            val loaded0 = cache.loadPreviewImage(context, "draft://a", rotationDegrees = 0, openInputStream = opener)
            assertNotNull(loaded0)
            val baseA = cache.get("draft://a")!!
            loaded0!!.release()
            assertFalse("Page release at 0 deg must not recycle cached base", baseA.isRecycled)

            val loaded90 = cache.loadPreviewImage(context, "draft://a", rotationDegrees = 90, openInputStream = opener)
            assertNotNull(loaded90)
            assertEquals(1, openCount.get())
            assertEquals(100, loaded90!!.imageBitmap.width)
            assertEquals(160, loaded90.imageBitmap.height)
            loaded90.release()
            assertFalse("Releasing rotated copy must not recycle cached base", baseA.isRecycled)

            val oomRotated =
                rotatePreviewBitmapWithoutRecyclingSource(
                    baseBitmap = baseA,
                    rotationDegrees = 90,
                    createRotatedBitmap = { _, _ -> throw OutOfMemoryError("simulated rotate OOM") },
                )
            assertNull(oomRotated)
            assertFalse("Rotation OOM must not recycle cached base", baseA.isRecycled)

            cache.loadPreviewImage(context, "draft://b", rotationDegrees = 0, openInputStream = opener)
            val baseB = cache.get("draft://b")!!
            cache.loadPreviewImage(context, "draft://c", rotationDegrees = 0, openInputStream = opener)
            val baseC = cache.get("draft://c")!!
            assertTrue("LRU eviction must recycle eldest entry", baseA.isRecycled)
            assertFalse(baseB.isRecycled)
            assertFalse(baseC.isRecycled)

            cache.retainAll(setOf("draft://c"))
            assertTrue("retainAll must recycle removed URI", baseB.isRecycled)
            assertFalse(baseC.isRecycled)

            cache.clear()
            assertTrue("clear must recycle all remaining entries", baseC.isRecycled)
            assertEquals(0, cache.size())
        }

    @Test
    fun computePreviewSampleSizeBoundsBothAxesAndGuardsOverflow() {
        assertEquals(4, computePreviewSampleSize(4032, 3024, MAX_EDITOR_PREVIEW_DIMENSION_PX))
        assertEquals(8, computePreviewSampleSize(8000, 1200, MAX_EDITOR_PREVIEW_DIMENSION_PX))
        assertEquals(16, computePreviewSampleSize(1080, 18000, MAX_EDITOR_PREVIEW_DIMENSION_PX))
        assertEquals(1, computePreviewSampleSize(1920, 1080, MAX_EDITOR_PREVIEW_DIMENSION_PX))
        assertEquals(1, computePreviewSampleSize(1200, 900, MAX_EDITOR_PREVIEW_DIMENSION_PX))
        assertEquals(512, computePreviewSampleSize(1000, 1000, 0))
    }

    @Test
    fun photoLightboxRendersErrorPlaceholderOnOutOfMemoryErrorWithoutCrashing() {
        val items = listOf(StagedAttachmentItem("draft://oom_page", "huge.jpg", StagedAttachmentKind.IMAGE))
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateSmsPhotoLightbox(
                    items = items,
                    itemKey = { _, item -> item.uri },
                    itemTitle = { item -> item.displayName },
                    itemContentDescription = { item -> item.displayName },
                    loadPageImage = { throw OutOfMemoryError("simulated lightbox OOM") },
                    onDismiss = {},
                    testTagPrefix = "oom_lightbox",
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("oom_lightbox_error").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("oom_lightbox_error").assertIsDisplayed()
    }

    @Test
    fun stagedPhotoEditorBottomBarRespectsLocalWindowInfoHeightAndMinimumFloor() {
        var containerHeightPx by mutableStateOf(0)

        composeRule.setContent {
            val baseWindowInfo = LocalWindowInfo.current
            val overriddenWindowInfo =
                remember(baseWindowInfo, containerHeightPx) {
                    object : WindowInfo by baseWindowInfo {
                        override val containerSize: IntSize
                            get() = IntSize(width = 320, height = containerHeightPx)
                    }
                }
            CompositionLocalProvider(
                LocalDensity provides Density(density = 1f, fontScale = 2.0f),
                LocalWindowInfo provides overriddenWindowInfo,
            ) {
                MySmsTheme(darkTheme = false) {
                    StagedPhotoEditorBottomBar(
                        isCropMode = true,
                        isActiveImageLoaded = true,
                        isSaving = false,
                        hasPendingEdits = true,
                        activePreset = PhotoCropAspectPreset.FREE,
                        statusAnnouncement = "Crop adjusted to 80% by 80%",
                        testTagPrefix = "window_info_bar",
                        onRotate90 = {},
                        onToggleCrop = {},
                        onSelectPreset = {},
                        onMoveCrop = { _, _ -> },
                        onResizeCrop = {},
                        onReset = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        fun bottomBarHeightDp() =
            composeRule
                .onNodeWithTag("window_info_bar_bottom_controls")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
                .height

        // Zero container height and compact 300.dp (42% = 126.dp) clamp to the 180.dp floor.
        assertEquals(180f, bottomBarHeightDp().value, 1f)

        containerHeightPx = 300
        composeRule.waitForIdle()
        assertEquals(180f, bottomBarHeightDp().value, 1f)

        // Taller 700.dp container height (42% = 294.dp) expands beyond 180.dp up to 294.dp.
        containerHeightPx = 700
        composeRule.waitForIdle()
        val tallerHeight = bottomBarHeightDp()
        assertTrue("Expected height > 180.dp for 700.dp container, got $tallerHeight", tallerHeight > 180.dp)
        assertTrue("Expected height <= 294.dp for 700.dp container, got $tallerHeight", tallerHeight <= 295.dp)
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
