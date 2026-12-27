package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlin.math.roundToInt

const val PHOTO_LIGHTBOX_MIN_ZOOM_SCALE = 1f
const val PHOTO_LIGHTBOX_DOUBLE_TAP_ZOOM_SCALE = 2.5f
const val PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE = 5f
const val PHOTO_LIGHTBOX_ZOOM_STEP = 0.5f
const val PHOTO_LIGHTBOX_MIN_PAN_STEP_PX = 48f
const val PHOTO_LIGHTBOX_PAN_STEP_FRACTION = 0.15f

/**
 * Steps [currentScale] by [delta] and clamps the result into
 * `[PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale]`.
 */
fun stepPhotoLightboxZoomScale(
    currentScale: Float,
    delta: Float,
    maxZoomScale: Float = PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
): Float {
    val safeMax = max(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale)
    return (currentScale + delta).coerceIn(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, safeMax)
}

/**
 * Clamps [offset] to the visible pan bounds for [scale] within [viewportSize].
 * Returns [Offset.Zero] when unzoomed (`scale <= PHOTO_LIGHTBOX_MIN_ZOOM_SCALE`) or when
 * [viewportSize] has non-positive dimensions.
 */
fun clampPhotoLightboxZoomOffset(
    offset: Offset,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) return Offset.Zero
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return Offset.Zero
    val maxX = max(0f, (viewportSize.width * (scale - 1f)) / 2f)
    val maxY = max(0f, (viewportSize.height * (scale - 1f)) / 2f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

/**
 * Clamps [nextScale] into `[PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale]` and updates
 * [currentOffset] to stay within the resulting pan bounds (or [Offset.Zero] at 1x).
 */
fun applyPhotoLightboxZoomScale(
    nextScale: Float,
    currentOffset: Offset,
    viewportSize: IntSize,
    maxZoomScale: Float = PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
): Pair<Float, Offset> {
    val safeMax = max(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale)
    val clampedScale = nextScale.coerceIn(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, safeMax)
    val nextOffset =
        if (clampedScale <= PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) {
            Offset.Zero
        } else {
            clampPhotoLightboxZoomOffset(currentOffset, clampedScale, viewportSize)
        }
    return clampedScale to nextOffset
}

/**
 * Applies a pan delta (`deltaX`, `deltaY`) to [currentOffset] and clamps to the bounds for
 * [scale] and [viewportSize]. Returns [Offset.Zero] when unzoomed.
 */
fun panPhotoLightboxZoomOffset(
    currentOffset: Offset,
    deltaX: Float,
    deltaY: Float,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) return Offset.Zero
    return clampPhotoLightboxZoomOffset(
        offset = Offset(currentOffset.x + deltaX, currentOffset.y + deltaY),
        scale = scale,
        viewportSize = viewportSize,
    )
}

/**
 * Combines a gesture [pan] and [zoom] delta against the current [scale] and [offset], clamping
 * both scale and offset to valid bounds.
 */
@Suppress("LongParameterList")
fun computePhotoLightboxTransform(
    scale: Float,
    offset: Offset,
    pan: Offset,
    zoom: Float,
    viewportSize: IntSize,
    maxZoomScale: Float = PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
): Pair<Float, Offset> {
    val safeMax = max(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale)
    val nextScale = (scale * zoom).coerceIn(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, safeMax)
    val nextOffset =
        if (nextScale > PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) {
            clampPhotoLightboxZoomOffset(offset + pan, nextScale, viewportSize)
        } else {
            Offset.Zero
        }
    return nextScale to nextOffset
}

/**
 * Toggles between 1x and [PHOTO_LIGHTBOX_DOUBLE_TAP_ZOOM_SCALE] (capped at [maxZoomScale]) on
 * double-tap.
 */
fun nextPhotoLightboxDoubleTapScale(
    currentScale: Float,
    maxZoomScale: Float = PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
): Float {
    val safeMax = max(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, maxZoomScale)
    return if (currentScale > PHOTO_LIGHTBOX_MIN_ZOOM_SCALE) {
        PHOTO_LIGHTBOX_MIN_ZOOM_SCALE
    } else {
        PHOTO_LIGHTBOX_DOUBLE_TAP_ZOOM_SCALE.coerceAtMost(safeMax)
    }
}

/**
 * Formats a zoom scale multiplier (e.g. `1.5f`) as a rounded percentage string (e.g. `"150%"`).
 */
fun formatPhotoLightboxZoomPercentage(scale: Float): String = "${(scale * 100f).roundToInt()}%"

/**
 * Formats a 1-based page counter (`"1 / 3"`) when [totalPages] > 1, or returns `null` for a
 * single-photo lightbox.
 */
fun formatPhotoLightboxPageCounter(
    currentPage: Int,
    totalPages: Int,
): String? = if (totalPages > 1) "${currentPage + 1} / $totalPages" else null
