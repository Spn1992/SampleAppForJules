package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal const val MIN_ZOOM_SCALE = 1f
internal const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
internal const val MAX_ZOOM_SCALE = 5f
internal const val ZOOM_STEP = 0.5f

internal fun stepZoomScale(
    currentScale: Float,
    delta: Float,
): Float = (currentScale + delta).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)

internal fun clampZoomOffset(
    offset: Offset,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= MIN_ZOOM_SCALE) return Offset.Zero
    if (viewportSize.width <= 0 || viewportSize.height <= 0) return offset
    val maxX = (viewportSize.width * (scale - 1f)) / 2f
    val maxY = (viewportSize.height * (scale - 1f)) / 2f
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

internal fun applyZoomScale(
    nextScale: Float,
    currentOffset: Offset,
    viewportSize: IntSize,
): Pair<Float, Offset> {
    val clampedScale = nextScale.coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
    val nextOffset =
        if (clampedScale <= MIN_ZOOM_SCALE) {
            Offset.Zero
        } else {
            clampZoomOffset(currentOffset, clampedScale, viewportSize)
        }
    return clampedScale to nextOffset
}

internal fun panZoomOffset(
    currentOffset: Offset,
    deltaX: Float,
    deltaY: Float,
    scale: Float,
    viewportSize: IntSize,
): Offset {
    if (scale <= MIN_ZOOM_SCALE) return Offset.Zero
    return clampZoomOffset(
        offset = Offset(currentOffset.x + deltaX, currentOffset.y + deltaY),
        scale = scale,
        viewportSize = viewportSize,
    )
}

internal fun formatZoomPercentage(scale: Float): String = "${(scale * 100f).roundToInt()}%"
