package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.view.KeyEvent as AndroidKeyEvent

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoLightboxHelpersTest {
    @Test
    fun `stepPhotoLightboxZoomScale clamps to min and configurable max zoom`() {
        assertEquals(1.5f, stepPhotoLightboxZoomScale(1f, PHOTO_LIGHTBOX_ZOOM_STEP))
        assertEquals(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, stepPhotoLightboxZoomScale(1f, -PHOTO_LIGHTBOX_ZOOM_STEP))
        assertEquals(
            PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
            stepPhotoLightboxZoomScale(PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE, PHOTO_LIGHTBOX_ZOOM_STEP),
        )
        assertEquals(4f, stepPhotoLightboxZoomScale(3.8f, PHOTO_LIGHTBOX_ZOOM_STEP, maxZoomScale = 4f))
        assertEquals(4f, stepPhotoLightboxZoomScale(4f, PHOTO_LIGHTBOX_ZOOM_STEP, maxZoomScale = 4f))
    }

    @Test
    fun `clampPhotoLightboxZoomOffset resets at 1x or empty viewport and clamps within bounds when zoomed`() {
        val viewport = IntSize(width = 400, height = 800)
        assertEquals(Offset.Zero, clampPhotoLightboxZoomOffset(Offset(100f, 100f), PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, viewport))
        assertEquals(Offset.Zero, clampPhotoLightboxZoomOffset(Offset(100f, 100f), 2f, IntSize.Zero))
        assertEquals(Offset(200f, -400f), clampPhotoLightboxZoomOffset(Offset(500f, -900f), 2f, viewport))
        assertEquals(Offset(-150f, 300f), clampPhotoLightboxZoomOffset(Offset(-150f, 300f), 2f, viewport))
    }

    @Test
    fun `applyPhotoLightboxZoomScale clamps scale and resets or re-clamps offset`() {
        val viewport = IntSize(width = 400, height = 800)

        val (resetScale, resetOffset) = applyPhotoLightboxZoomScale(0.5f, Offset(120f, -200f), viewport)
        assertEquals(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, resetScale)
        assertEquals(Offset.Zero, resetOffset)

        val (clampedScale, clampedOffset) =
            applyPhotoLightboxZoomScale(nextScale = 6f, currentOffset = Offset(1000f, -2000f), viewportSize = viewport, maxZoomScale = 4f)
        assertEquals(4f, clampedScale)
        assertEquals(Offset(600f, -1200f), clampedOffset)
    }

    @Test
    fun `panPhotoLightboxZoomOffset and computePhotoLightboxTransform enforce bounds`() {
        val viewport = IntSize(width = 400, height = 800)

        assertEquals(Offset.Zero, panPhotoLightboxZoomOffset(Offset(10f, 10f), 50f, -50f, 1f, viewport))
        assertEquals(Offset(200f, -350f), panPhotoLightboxZoomOffset(Offset(180f, -300f), 80f, -50f, 2f, viewport))

        val (tScale, tOffset) =
            computePhotoLightboxTransform(
                scale = 2f,
                offset = Offset(100f, 100f),
                pan = Offset(500f, -500f),
                zoom = 3f,
                viewportSize = viewport,
                maxZoomScale = 4f,
            )
        assertEquals(4f, tScale)
        assertEquals(Offset(600f, -400f), tOffset)

        val (unzoomedScale, unzoomedOffset) =
            computePhotoLightboxTransform(
                scale = 2f,
                offset = Offset(100f, 100f),
                pan = Offset(20f, 20f),
                zoom = 0.25f,
                viewportSize = viewport,
            )
        assertEquals(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, unzoomedScale)
        assertEquals(Offset.Zero, unzoomedOffset)
    }

    @Test
    fun `nextPhotoLightboxDoubleTapScale and formatters match expected output`() {
        assertEquals(PHOTO_LIGHTBOX_DOUBLE_TAP_ZOOM_SCALE, nextPhotoLightboxDoubleTapScale(1f, maxZoomScale = 5f))
        assertEquals(PHOTO_LIGHTBOX_DOUBLE_TAP_ZOOM_SCALE, nextPhotoLightboxDoubleTapScale(1f, maxZoomScale = 4f))
        assertEquals(2f, nextPhotoLightboxDoubleTapScale(1f, maxZoomScale = 2f))
        assertEquals(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, nextPhotoLightboxDoubleTapScale(2.5f))

        assertEquals("100%", formatPhotoLightboxZoomPercentage(1f))
        assertEquals("150%", formatPhotoLightboxZoomPercentage(1.5f))
        assertEquals("250%", formatPhotoLightboxZoomPercentage(2.5f))

        assertNull(formatPhotoLightboxPageCounter(currentPage = 0, totalPages = 1))
        assertEquals("1 / 3", formatPhotoLightboxPageCounter(currentPage = 0, totalPages = 3))
        assertEquals("3 / 3", formatPhotoLightboxPageCounter(currentPage = 2, totalPages = 3))
    }

    @Test
    fun `handlePhotoLightboxKeyEvent handles PageUp PageDown and ignores Escape or KeyUp`() {
        var prevCount = 0
        var nextCount = 0

        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PAGE_DOWN),
                isLoaded = true,
                isZoomed = false,
                canGoNext = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onNextPage = { nextCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PAGE_UP),
                isLoaded = true,
                isZoomed = false,
                canGoPrevious = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onPreviousPage = { prevCount++ },
            ),
        )
        assertFalse(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_ESCAPE),
                isLoaded = true,
                isZoomed = false,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
            ),
        )
        assertFalse(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PAGE_DOWN, action = AndroidKeyEvent.ACTION_UP),
                isLoaded = true,
                isZoomed = false,
                canGoNext = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onNextPage = { nextCount++ },
            ),
        )
        assertEquals(1, prevCount)
        assertEquals(1, nextCount)
    }

    @Test
    fun `handlePhotoLightboxKeyEvent enforces modifier-gated zoom shortcuts`() {
        var zoomInCount = 0
        var zoomOutCount = 0
        var resetCount = 0

        assertFalse(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PLUS),
                isLoaded = true,
                isZoomed = false,
                onZoomIn = { zoomInCount++ },
                onZoomOut = { zoomOutCount++ },
                onResetZoom = { resetCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_PLUS, AndroidKeyEvent.META_CTRL_ON),
                isLoaded = true,
                isZoomed = false,
                onZoomIn = { zoomInCount++ },
                onZoomOut = { zoomOutCount++ },
                onResetZoom = { resetCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_MINUS, AndroidKeyEvent.META_ALT_ON),
                isLoaded = true,
                isZoomed = true,
                onZoomIn = { zoomInCount++ },
                onZoomOut = { zoomOutCount++ },
                onResetZoom = { resetCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_0, AndroidKeyEvent.META_META_ON),
                isLoaded = true,
                isZoomed = true,
                onZoomIn = { zoomInCount++ },
                onZoomOut = { zoomOutCount++ },
                onResetZoom = { resetCount++ },
            ),
        )
        assertEquals(1, zoomInCount)
        assertEquals(1, zoomOutCount)
        assertEquals(1, resetCount)
    }

    @Test
    fun `handlePhotoLightboxKeyEvent leaves directional arrows unconsumed when disabled`() {
        var prevCount = 0
        var nextCount = 0
        val pans = mutableListOf<Pair<Float, Float>>()

        assertFalse(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_RIGHT),
                isLoaded = true,
                isZoomed = false,
                canGoPrevious = true,
                canGoNext = true,
                enableDirectionalArrowNavigation = false,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onPan = { dx, dy -> pans += dx to dy },
                onPreviousPage = { prevCount++ },
                onNextPage = { nextCount++ },
            ),
        )
        assertFalse(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_UP),
                isLoaded = true,
                isZoomed = true,
                enableDirectionalArrowNavigation = false,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onPan = { dx, dy -> pans += dx to dy },
            ),
        )
        assertEquals(0, prevCount)
        assertEquals(0, nextCount)
        assertTrue(pans.isEmpty())
    }

    @Test
    fun `handlePhotoLightboxKeyEvent supports directional arrow paging and panning when enabled`() {
        var prevCount = 0
        var nextCount = 0
        val pans = mutableListOf<Pair<Float, Float>>()

        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_RIGHT),
                isLoaded = true,
                isZoomed = false,
                canGoNext = true,
                enableDirectionalArrowNavigation = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onNextPage = { nextCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_LEFT),
                isLoaded = true,
                isZoomed = false,
                canGoPrevious = true,
                enableDirectionalArrowNavigation = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onPreviousPage = { prevCount++ },
            ),
        )
        assertTrue(
            handlePhotoLightboxKeyEvent(
                event = keyEvent(AndroidKeyEvent.KEYCODE_DPAD_UP),
                isLoaded = true,
                isZoomed = true,
                enableDirectionalArrowNavigation = true,
                onZoomIn = {},
                onZoomOut = {},
                onResetZoom = {},
                onPan = { dx, dy -> pans += dx to dy },
            ),
        )
        assertEquals(1, nextCount)
        assertEquals(1, prevCount)
        assertEquals(listOf(0f to 1f), pans)
    }

    private fun keyEvent(
        keyCode: Int,
        metaState: Int = 0,
        action: Int = AndroidKeyEvent.ACTION_DOWN,
    ): KeyEvent = KeyEvent(AndroidKeyEvent(0L, 0L, action, keyCode, 0, metaState))
}
