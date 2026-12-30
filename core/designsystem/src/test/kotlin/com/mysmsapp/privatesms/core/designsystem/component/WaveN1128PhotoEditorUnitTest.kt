package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.saveable.SaverScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1128PhotoEditorUnitTest {
    @Test
    fun aspectLockedCropResizeHonorsVerticalOnlyHorizontalOnlyAndDiagonalDrags() {
        val presets =
            listOf(
                PhotoCropAspectPreset.SQUARE_1_1,
                PhotoCropAspectPreset.FOUR_THREE_4_3,
                PhotoCropAspectPreset.SIXTEEN_NINE_16_9,
            )
        val imageAspect = 1.5f
        for (preset in presets) {
            val expectedRatio = requireNotNull(preset.ratio)
            val base = fitCropRectToAspectPreset(preset, imageAspect)
            val shrunk =
                stepResizeNormalizedCropRect(
                    rect = base,
                    expand = false,
                    preset = preset,
                    imageAspectRatio = imageAspect,
                    step = 0.24f,
                )
            for (handle in CropHandle.entries) {
                val isTop = handle == CropHandle.TOP_LEFT || handle == CropHandle.TOP_RIGHT
                val isLeft = handle == CropHandle.TOP_LEFT || handle == CropHandle.BOTTOM_LEFT
                val verticalInward = if (isTop) 0.12f else -0.12f
                val horizontalInward = if (isLeft) 0.12f else -0.12f

                val byVertical =
                    resizeNormalizedCropRect(shrunk, handle, 0f, verticalInward, preset, imageAspect)
                assertTrue("Vertical drag must shrink $preset $handle", byVertical.width < shrunk.width - 0.005f)
                assertAspectAndBounds(byVertical, expectedRatio, imageAspect)

                val byHorizontal =
                    resizeNormalizedCropRect(shrunk, handle, horizontalInward, 0f, preset, imageAspect)
                assertTrue("Horizontal drag must shrink $preset $handle", byHorizontal.width < shrunk.width - 0.005f)
                assertAspectAndBounds(byHorizontal, expectedRatio, imageAspect)

                val byDiagonal =
                    resizeNormalizedCropRect(
                        shrunk,
                        handle,
                        -horizontalInward * 0.5f,
                        -verticalInward,
                        preset,
                        imageAspect,
                    )
                assertTrue("Diagonal outward drag must expand $preset $handle", byDiagonal.width > shrunk.width + 0.005f)
                assertAspectAndBounds(byDiagonal, expectedRatio, imageAspect)
            }
        }
    }

    @Test
    fun editorStateSaverRoundTripsTransformsPresetsCropModeAndReconcilesRemovedUris() {
        val original = StagedPhotoEditorState()
        val rect1 = NormalizedCropRect(0.1f, 0.2f, 0.8f, 0.9f)
        original.transformsByUri["draft://1"] = StagedPhotoTransform(rotationDegrees = 90, cropRect = rect1)
        original.transformsByUri["draft://stale"] = StagedPhotoTransform(rotationDegrees = 180)
        original.aspectPresetsByUri["draft://1"] = PhotoCropAspectPreset.FOUR_THREE_4_3
        original.aspectPresetsByUri["draft://stale"] = PhotoCropAspectPreset.SQUARE_1_1
        original.isCropMode = true

        val saved = with(StagedPhotoEditorStateSaver) { SaverScope { true }.save(original) }
        assertNotNull(saved)
        val restored = requireNotNull(StagedPhotoEditorStateSaver.restore(saved!!))

        assertTrue(restored.isCropMode)
        assertEquals(90, restored.rotationFor("draft://1"))
        assertEquals(rect1.left, restored.transformFor("draft://1").cropRect.left, 0.0001f)
        assertEquals(rect1.bottom, restored.transformFor("draft://1").cropRect.bottom, 0.0001f)
        assertEquals(PhotoCropAspectPreset.FOUR_THREE_4_3, restored.presetFor("draft://1"))
        assertTrue(restored.hasAnyPendingEdits)

        restored.reconcileAttachments(
            listOf(StagedAttachmentItem("draft://1", "one.png", StagedAttachmentKind.IMAGE)),
        )
        assertFalse(restored.transformsByUri.containsKey("draft://stale"))
        assertFalse(restored.aspectPresetsByUri.containsKey("draft://stale"))
        assertTrue(restored.transformsByUri.containsKey("draft://1"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun savePendingItemsSavesAllEditedPhotosInOrderAndHandlesPartialFailure() =
        runTest {
            val item1 = StagedAttachmentItem("draft://1", "one.png", StagedAttachmentKind.IMAGE)
            val item2 = StagedAttachmentItem("draft://2", "two.png", StagedAttachmentKind.IMAGE)
            val item3 = StagedAttachmentItem("draft://3", "three.png", StagedAttachmentKind.IMAGE)
            val attachments = listOf(item1, item2, item3)
            val state = StagedPhotoEditorState()
            state.rotateClockwise90(item1.uri, "Rotated %d")
            state.updateCropRect(item3.uri, NormalizedCropRect(0.1f, 0.1f, 0.9f, 0.9f))

            val attempted = mutableListOf<String>()
            var dismissed = false
            state.savePendingItems(
                scope = this,
                attachments = attachments,
                saveHandler = { item, _ ->
                    attempted += item.uri
                    item.uri == item1.uri
                },
                saveFailedMessage = "Save failed",
                onDismiss = { dismissed = true },
            )
            advanceUntilIdle()

            assertEquals(listOf(item1.uri, item3.uri), attempted)
            assertFalse("Dialog must stay open on partial failure", dismissed)
            assertEquals("Save failed", state.statusAnnouncement)
            assertTrue("First item must be cleared after succeeding", state.transformFor(item1.uri).isIdentity)
            assertFalse("Failed item must retain pending edits", state.transformFor(item3.uri).isIdentity)

            state.savePendingItems(
                scope = this,
                attachments = attachments,
                saveHandler = { _, _ -> true },
                saveFailedMessage = "Save failed",
                onDismiss = { dismissed = true },
            )
            advanceUntilIdle()

            assertTrue("Dialog must dismiss once all remaining edits succeed", dismissed)
            assertFalse(state.hasAnyPendingEdits)
        }

    @Test
    fun previewDecoderReturnsNullAndRecyclesSourceBitmapOnOutOfMemoryError() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val oomStream =
            object : InputStream() {
                override fun read(): Int = throw OutOfMemoryError("simulated stream OOM")

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = throw OutOfMemoryError("simulated buffer OOM")
            }
        val streamResult =
            decodePreviewBitmapWithRotation(
                context = context,
                uriString = "draft://oom",
                rotationDegrees = 0,
                maxDimensionPx = MAX_EDITOR_PREVIEW_DIMENSION_PX,
                openInputStream = { oomStream },
            )
        assertNull(streamResult)

        val sourceBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val rotatedResult =
            applyClockwiseRotationAndRecycleSource(
                oriented = sourceBitmap,
                rotationDegrees = 90,
                createRotatedBitmap = { _, _ -> throw OutOfMemoryError("simulated rotate OOM") },
            )
        assertNull(rotatedResult)
        assertTrue("Source bitmap must be recycled on OOM", sourceBitmap.isRecycled)
    }

    private fun assertAspectAndBounds(
        rect: NormalizedCropRect,
        expectedRatio: Float,
        imageAspect: Float,
    ) {
        assertTrue(rect.left >= -0.0001f && rect.right <= 1.0001f)
        assertTrue(rect.top >= -0.0001f && rect.bottom <= 1.0001f)
        assertTrue(rect.width >= NormalizedCropRect.MIN_CROP_FRACTION - 0.001f)
        assertTrue(rect.height >= NormalizedCropRect.MIN_CROP_FRACTION - 0.001f)
        val actualRatio = (rect.width * imageAspect) / rect.height
        assertEquals(expectedRatio, actualRatio, 0.02f)
    }
}
